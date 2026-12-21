package com.nova.agent.routines

import com.nova.agent.core.LineEscape

/** One step: an ordinary tool call with fixed arguments, run through ActionExecutor like any other. */
data class RoutineStep(val tool: String, val args: Map<String, String>)

/** A named, user-defined sequence of steps ("Good morning"). Created and edited only in Settings. */
data class Routine(val id: String, val name: String, val steps: List<RoutineStep>)

/** The file format. Pure, unit-tested. */
object Routines {
    /**
     * `R <tab> id <tab> name`, then one `S <tab> tool <tab> key=value <tab> ...` line per step.
     * Every field is escaped (backslash, tab, newline), so messages survive unchanged.
     */
    fun encode(list: List<Routine>): String = buildString {
        for (r in list) {
            append("R\t").append(LineEscape.escape(r.id)).append('\t').append(LineEscape.escape(r.name)).append('\n')
            for (s in r.steps) {
                append("S\t").append(LineEscape.escape(s.tool))
                for ((k, v) in s.args) append('\t').append(LineEscape.escape(k)).append('=').append(LineEscape.escape(v))
                append('\n')
            }
        }
    }.trimEnd('\n')

    /** Corrupt lines are skipped; steps before any routine line and routines without steps are dropped. */
    fun decode(text: String): List<Routine> {
        val out = mutableListOf<Routine>()
        var current: Routine? = null
        fun flush() { current?.takeIf { it.steps.isNotEmpty() }?.let(out::add); current = null }
        for (line in text.lines()) {
            val parts = line.split('\t')
            when (parts[0]) {
                "R" -> {
                    flush()
                    if (parts.size == 3 && parts[1].isNotBlank() && parts[2].isNotBlank()) {
                        current = Routine(LineEscape.unescape(parts[1]), LineEscape.unescape(parts[2]), emptyList())
                    }
                }
                "S" -> {
                    val r = current ?: continue
                    if (parts.size < 2 || parts[1].isBlank()) continue
                    val args = parts.drop(2).mapNotNull { field ->
                        val eq = field.indexOf('=')
                        if (eq <= 0) null else LineEscape.unescape(field.substring(0, eq)) to LineEscape.unescape(field.substring(eq + 1))
                    }.toMap()
                    current = r.copy(steps = r.steps + RoutineStep(LineEscape.unescape(parts[1]), args))
                }
            }
        }
        flush()
        return out
    }
}
