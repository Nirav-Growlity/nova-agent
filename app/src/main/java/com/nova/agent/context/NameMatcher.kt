package com.nova.agent.context

import com.nova.agent.core.Fuzzy

/** A candidate and how well it matched. */
data class Scored<T>(val item: T, val name: String, val score: Double, val why: String)

sealed class NameMatch<T> {
    /** One clear, strong match: safe to act on (after the usual confirmation). */
    data class Unique<T>(val match: Scored<T>) : NameMatch<T>()

    /** Several close candidates, or one that's only a guess: ask the user. */
    data class Unsure<T>(val candidates: List<Scored<T>>) : NameMatch<T>()

    data class NotFound<T>(val query: String) : NameMatch<T>()
}

/**
 * Fuzzy matching of a spoken name against contacts or saved places. Learned corrections come
 * first ("shooty" -> Shruti, from "no, I said Shruti"), then exact name, a single word of it
 * ("Shruti" -> "Shruti Rao"), word prefix, an Indian-English sound-alike key, and spelling distance.
 *
 * Only a strong match with no close rival is [NameMatch.Unique]. Calls and messages act on a
 * name, so a guess is returned as [NameMatch.Unsure] and Claude asks before going further.
 */
object NameMatcher {
    const val STRONG = 0.85
    private const val MIN_SCORE = 0.6
    private const val CLEAR_GAP = 0.08

    /**
     * @param aliases learned corrections: compact(heard) -> the exact name it means.
     */
    fun <T> match(query: String, items: List<T>, nameOf: (T) -> String, aliases: Map<String, String> = emptyMap()): NameMatch<T> {
        val q = Fuzzy.compact(query)
        if (q.isEmpty()) return NameMatch.NotFound(query)
        val aliasTarget = aliases[q]?.let(Fuzzy::compact)

        val scored = items.map { item ->
            val name = nameOf(item)
            if (aliasTarget != null && Fuzzy.compact(name) == aliasTarget) Scored(item, name, 1.0, "learned")
            else score(query, q, item, name)
        }.filter { it.score >= MIN_SCORE }.sortedByDescending { it.score }

        if (scored.isEmpty()) return NameMatch.NotFound(query)
        val top = scored.first()
        val rivals = scored.drop(1).filter { top.score - it.score < CLEAR_GAP }
        return if (top.score >= STRONG && rivals.isEmpty()) NameMatch.Unique(top)
        else NameMatch.Unsure((listOf(top) + rivals).take(4))
    }

    private fun <T> score(rawQuery: String, q: String, item: T, name: String): Scored<T> {
        val full = Fuzzy.compact(name)
        val words = Fuzzy.words(name)
        val queryWords = Fuzzy.words(rawQuery)
        val candidates = buildList {
            if (full == q) add(1.0 to "exact")
            if (queryWords.size > 1 && queryWords.all { it in words }) add(0.95 to "all words")
            if (queryWords.size == 1 && words.firstOrNull() == q) add(0.9 to "first name")
            if (queryWords.size == 1 && words.drop(1).any { it == q }) add(0.87 to "one word")
            if (q.length >= 3 && words.any { it.startsWith(q) }) add(0.8 to "word prefix")
            val key = PhoneticKey.of(rawQuery)
            if (key.length >= 2 && (key == PhoneticKey.of(name) || (queryWords.size == 1 && words.any { PhoneticKey.of(it) == key }))) {
                add(0.82 to "sounds like")
            }
            val similarity = maxOf(Fuzzy.similarity(q, full), words.maxOfOrNull { Fuzzy.similarity(q, it) } ?: 0.0)
            if (similarity >= 0.75) add(0.84 * similarity to "spelling")
        }
        val best = candidates.maxByOrNull { it.first } ?: (0.0 to "none")
        return Scored(item, name, best.first, best.second)
    }
}

/**
 * A sound-alike key for Indian names as an English recognizer spells them: Shruti / Shruthi /
 * Sruti -> "srt", Priya / Preeya -> "pr", Vikram / Wikram -> "vkrm". Aspirated consonants lose
 * their h, w and v merge, doubled letters collapse, and vowels after the first letter are dropped.
 */
object PhoneticKey {
    private val RULES = listOf(
        "ph" to "f", "sh" to "s", "th" to "t", "dh" to "d", "bh" to "b", "kh" to "k", "gh" to "g",
        "jh" to "j", "ck" to "k", "q" to "k", "x" to "ks", "z" to "j", "w" to "v", "ee" to "i", "oo" to "u", "y" to "i",
    )

    fun of(text: String): String {
        var s = Fuzzy.compact(text).filter { it.isLetter() }
        if (s.isEmpty()) return ""
        for ((from, to) in RULES) s = s.replace(from, to)
        val collapsed = StringBuilder()
        for (c in s) if (collapsed.isEmpty() || collapsed.last() != c) collapsed.append(c)
        return collapsed.first() + collapsed.substring(1).filter { it !in "aeiouh" }
    }
}
