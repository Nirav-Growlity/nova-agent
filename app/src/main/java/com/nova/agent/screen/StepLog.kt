package com.nova.agent.screen

import com.nova.agent.core.ContextText

/**
 * What a task has done so far, in short lines. A long task starts its conversation over from this
 * before it gets large, so it must hold what Claude can't see on the screen: what was added, what
 * the user answered, and above all what the user or the phone said no to.
 */
class StepLog {
    private enum class Weight { STEP, NOTE, ANSWER }
    private class Line(val text: String, val weight: Weight)
    private val lines = mutableListOf<Line>()

    val isEmpty: Boolean get() = lines.isEmpty()

    /** @param keep the last to be left out: a "no", or something the user answered or said yes to. */
    fun add(what: String, result: String, keep: Boolean = false) {
        lines += Line("${lines.size + 1}. ${clean(what)} -> ${clean(result)}", if (keep) Weight.ANSWER else Weight.STEP)
    }

    fun note(text: String) {
        if (text.isNotBlank()) lines += Line("${lines.size + 1}. your note: ${clean(text)}", Weight.NOTE)
    }

    fun render(): String {
        val recent = lines.takeLast(RECENT).toSet()
        val chosen = lines.filter { it.weight != Weight.STEP || it in recent }
        // Oldest first out, but Claude's notes only when no plain step is left to drop, and what
        // the user said last of all.
        var room = MAX_CHARS
        val fitting = chosen.asReversed().sortedByDescending { it.weight }
            .filter { room -= it.text.length + 1; room >= 0 }.toSet()
        val shown = chosen.filter { it in fitting }
        return buildString {
            if (shown.size < lines.size) appendLine("(${lines.size - shown.size} earlier steps left out)")
            append(shown.joinToString("\n") { it.text })
        }
    }

    private fun clean(text: String) = ContextText.clean(text, MAX_PART)

    private companion object {
        const val MAX_PART = 200
        const val RECENT = 30
        const val MAX_CHARS = 5_000
    }
}
