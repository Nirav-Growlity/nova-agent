package com.nova.agent.context

import com.nova.agent.core.ContextText
import com.nova.agent.core.Fuzzy

/** The remembered facts that go into one request's `<context>` block. */
data class MemorySelection(
    val places: List<Fact> = emptyList(),
    val people: List<Fact> = emptyList(),
    val preferences: List<Fact> = emptyList(),
    /** Safe facts left out to keep the context small; Claude can call recall for them. */
    val notShown: Int = 0,
)

/**
 * Picks a compact, relevant slice of memory for one request, so the whole store is never sent.
 * Preferences (at most four short values) always go. Places and people are ranked: mentioned in
 * this request first, then home/work, then other people, newest first; at most [MAX_FACTS] facts
 * and [MAX_CHARS] characters. A fact that fails [MemoryRules.isSafeText] (a number or secret that
 * got into an old file) is dropped here and never sent. Pure, unit-tested.
 */
object MemoryContext {
    const val MAX_FACTS = 12
    const val MAX_CHARS = 600
    const val MAX_KEY = MemoryRules.MAX_KEY
    const val MAX_VALUE = 80

    private val anchors = setOf("home", "work", "office")
    private val fillerWords = setOf("my", "the", "a", "an", "to", "of", "at", "in", "on", "and")

    fun select(facts: List<Fact>, userWords: List<String>): MemorySelection {
        val safe = facts.filter { MemoryRules.isSafeText(it.key) && MemoryRules.isSafeText(it.value) }
            .map { it.copy(key = ContextText.clean(it.key, MAX_KEY), value = ContextText.clean(it.value, MAX_VALUE)) }
            .filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
        val said = userWords.flatMap(Fuzzy::words).filter { it !in fillerWords }.toSet()

        val preferences = safe.filter { it.kind == FactKind.PREFERENCE }
            .associateBy { it.key }.values.sortedBy { Preference.entries.indexOfFirst { p -> p.key == it.key } }
        val ranked = safe.filter { it.kind != FactKind.PREFERENCE }
            .sortedWith(compareByDescending<Fact> { score(it, said) }.thenByDescending { it.updatedAt })

        val chosen = mutableListOf<Fact>()
        var chars = 0
        for (fact in ranked) {
            if (chosen.size >= MAX_FACTS) break
            val cost = line(fact).length + SEPARATOR.length
            if (chars + cost > MAX_CHARS) continue // a shorter fact further down may still fit
            chosen += fact
            chars += cost
        }
        return MemorySelection(
            places = chosen.filter { it.kind == FactKind.PLACE },
            people = chosen.filter { it.kind == FactKind.PERSON },
            preferences = preferences,
            notShown = ranked.size - chosen.size,
        )
    }

    /** Characters the selected places and people take in the context block. */
    fun renderedLength(selection: MemorySelection): Int =
        (selection.places + selection.people).sumOf { line(it).length + SEPARATOR.length }

    fun line(fact: Fact): String = "${fact.key} = ${fact.value}"

    const val SEPARATOR = "; "

    private fun score(fact: Fact, said: Set<String>): Int = when {
        mentioned(fact.key, said) -> 3
        fact.kind == FactKind.PLACE && Facts.matchKey(fact.key) in anchors -> 2
        fact.kind == FactKind.PERSON -> 1
        else -> 0
    }

    private fun mentioned(key: String, said: Set<String>): Boolean =
        Fuzzy.words(key).filter { it !in fillerWords && it.length >= 3 }.any { word ->
            said.any { it == word || (it.length >= 4 && Fuzzy.similarity(it, word) >= 0.8) }
        }
}
