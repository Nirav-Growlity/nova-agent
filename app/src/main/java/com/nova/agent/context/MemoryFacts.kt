package com.nova.agent.context

import com.nova.agent.core.Fuzzy
import com.nova.agent.core.LineEscape

enum class FactKind(val label: String) {
    /** Place name -> address ("gym" -> "Cult, HSR Layout"). */
    PLACE("place"),

    /** Relationship or nickname -> exact contact name ("my boss" -> "Rahul Verma"). Never a number. */
    PERSON("person"),

    /** One of [Preference] -> its normalised value. */
    PREFERENCE("preference"),
}

/** Something the user asked Nova to keep. Stored encrypted on the phone (see MemoryStore). */
data class Fact(val kind: FactKind, val key: String, val value: String, val updatedAt: Long = 0L)

/** The preferences Nova knows how to use. */
enum class Preference(val key: String, val label: String) {
    MUSIC_APP("music_app", "music app"),
    NAV_MODE("nav_mode", "navigation"),
    REPLY_LANGUAGE("reply_language", "reply language"),
    QUIET_HOURS("quiet_hours", "quiet hours");

    companion object {
        /** By key or label, ignoring case, spaces and underscores ("music app", "Music_App"). */
        fun of(name: String): Preference? = entries.firstOrNull {
            Fuzzy.compact(it.key) == Fuzzy.compact(name) || Fuzzy.compact(it.label) == Fuzzy.compact(name)
        }
    }
}

/** List rules and the file format. Pure, unit-tested. */
object Facts {
    const val MAX = 200

    /** What makes two keys the same: case, punctuation and a leading "my" don't count ("My boss" = "boss"). */
    fun matchKey(key: String): String = Fuzzy.compact(withoutMy(key))

    fun withoutMy(key: String): String = key.trim().replace(Regex("^(?i)my\\s+"), "")

    /** Adds or replaces (same kind + same key), newest last, oldest dropped past [MAX]. */
    fun upsert(list: List<Fact>, new: Fact): List<Fact> =
        (list.filterNot { it.kind == new.kind && matchKey(it.key) == matchKey(new.key) } + new).takeLast(MAX)

    fun find(list: List<Fact>, kind: FactKind, key: String): Fact? =
        list.lastOrNull { it.kind == kind && matchKey(it.key) == matchKey(key) }

    fun remove(list: List<Fact>, kind: FactKind, key: String): List<Fact> =
        list.filterNot { it.kind == kind && matchKey(it.key) == matchKey(key) }

    /** compact(key) -> contact name, with and without a leading "my", for NameMatcher. */
    fun contactAliases(list: List<Fact>): Map<String, String> = buildMap {
        for (fact in list.filter { it.kind == FactKind.PERSON }) {
            put(Fuzzy.compact(fact.key), fact.value)
            put(matchKey(fact.key), fact.value)
        }
    }

    fun places(list: List<Fact>): List<SavedPlace> =
        list.filter { it.kind == FactKind.PLACE }.map { SavedPlace(it.key, it.value) }

    fun preference(list: List<Fact>, preference: Preference): String? =
        list.lastOrNull { it.kind == FactKind.PREFERENCE && it.key == preference.key }?.value

    /** One fact per line: KIND <tab> key <tab> value <tab> updatedAt, each field escaped. */
    fun encode(list: List<Fact>): String = list.joinToString("\n") {
        listOf(it.kind.name, LineEscape.escape(it.key), LineEscape.escape(it.value), it.updatedAt.toString()).joinToString("\t")
    }

    fun decode(text: String): List<Fact> = text.lines().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 4) return@mapNotNull null
        val kind = FactKind.entries.firstOrNull { it.name == parts[0] } ?: return@mapNotNull null
        val key = LineEscape.unescape(parts[1])
        val value = LineEscape.unescape(parts[2])
        val at = parts[3].toLongOrNull() ?: return@mapNotNull null
        if (key.isBlank() || value.isBlank()) null else Fact(kind, key, value, at)
    }
}
