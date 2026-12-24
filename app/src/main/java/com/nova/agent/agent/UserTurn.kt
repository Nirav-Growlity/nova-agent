package com.nova.agent.agent

import com.nova.agent.audio.AudioMode
import com.nova.agent.context.Correction
import com.nova.agent.context.MemoryContext
import com.nova.agent.context.MemorySelection
import com.nova.agent.context.Preference
import com.nova.agent.context.SavedPlace
import com.nova.agent.core.ContextText
import com.nova.agent.core.InputChannel
import com.nova.agent.voice.stt.Hypothesis

sealed class UserInput {
    data class Speech(val hypotheses: List<Hypothesis>) : UserInput()
    data class Typed(val text: String, val shared: String? = null) : UserInput()

    /** The user's own words, for AgentSession (every speech alternative counts). */
    fun words(): List<String> = when (this) {
        is Speech -> hypotheses.map { it.text }
        is Typed -> listOf(text)
    }

    /** What the chat screen shows. */
    fun display(): String = when (this) {
        is Speech -> hypotheses.firstOrNull()?.text.orEmpty()
        is Typed -> if (shared != null) "$text\n[shared] ${shared.take(200)}" else text
    }
}

/** Per-request facts. Lives in the user message so the cached system prompt never changes. */
data class TurnContext(
    val channel: InputChannel,
    val audioMode: AudioMode,
    val phoneLocked: Boolean,
    val whisper: Boolean,
    val speakerConfidence: Float,
    val repliesSpoken: Boolean,
    /** Local time as the user would say it, e.g. "Sat 19 Dec 2026, 14:05". */
    val localTime: String,
    val places: List<SavedPlace>,
    val contacts: List<String>,
    /** Names learned from the user's corrections. */
    val learned: List<Correction>,
    val apps: List<String>,
    /** Remembered facts picked for this request (M6): never the whole store. */
    val memory: MemorySelection = MemorySelection(),
    /** The user's quiet hours are on right now. */
    val quietHoursNow: Boolean = false,
    /** Names of the user's routines (never their steps). */
    val routines: List<String> = emptyList(),
)

object UserTurn {
    fun render(input: UserInput, ctx: TurnContext): String = buildString {
        appendLine("<context>")
        appendLine("channel: ${if (ctx.channel.isVoice) "voice" else "typed"} (${ctx.channel.label})")
        appendLine("audio_mode: ${ctx.audioMode.name.lowercase()}")
        appendLine("phone_locked: ${yesNo(ctx.phoneLocked)}")
        if (ctx.channel.isVoice) {
            appendLine("whisper: ${yesNo(ctx.whisper)}")
            appendLine("speaker_confidence: ${"%.2f".format(ctx.speakerConfidence)}")
        }
        appendLine("replies: ${if (ctx.repliesSpoken) "spoken aloud" else "shown as text"}")
        appendLine(
            "personal_content_aloud: " + when {
                !ctx.repliesSpoken -> "not applicable (replies are shown as text)"
                ctx.audioMode == AudioMode.EARPHONE -> "allowed (earphones)"
                else -> "ask first (phone speaker)"
            }
        )
        appendLine("local_time: ${ctx.localTime}")
        appendLine("saved_places: " + ctx.places.joinToString("; ") { "${c(it.name)} = ${c(it.address)}" }.ifEmpty { "none" })
        appendLine("contacts: " + ctx.contacts.joinToString(", ") { c(it) }.ifEmpty { "none available" })
        if (ctx.learned.isNotEmpty()) {
            appendLine("learned_names: " + ctx.learned.joinToString("; ") { "\"${c(it.heard)}\" = ${c(it.meant)}" })
        }
        memory(ctx.memory, ctx.quietHoursNow)
        if (ctx.routines.isNotEmpty()) appendLine("routines: " + ctx.routines.joinToString("; ") { c(it) })
        appendLine("installed_apps: " + ctx.apps.joinToString(", ") { c(it) })
        appendLine("</context>")
        when (input) {
            is UserInput.Speech -> {
                appendLine("<speech>")
                input.hypotheses.forEachIndexed { i, h ->
                    append("${i + 1}. ").append(h.text)
                    h.confidence?.let { append(" (confidence ${"%.2f".format(it)})") }
                    appendLine()
                }
                append("</speech>")
            }
            is UserInput.Typed -> {
                append("<typed>").append(input.text.take(MAX_TYPED))
                input.shared?.let {
                    append("\n<shared>\n").append(ContextMeter.clip(it, MAX_SHARED_TOKENS)).append("\n</shared>")
                }
                append("</typed>")
            }
        }
    }

    /** Remembered facts (already selected, checked and cleaned by MemoryContext). */
    private fun StringBuilder.memory(m: MemorySelection, quietNow: Boolean) {
        if (m.places.isNotEmpty()) appendLine("remembered_places: " + m.places.joinToString(MemoryContext.SEPARATOR, transform = MemoryContext::line))
        if (m.people.isNotEmpty()) appendLine("remembered_people: " + m.people.joinToString(MemoryContext.SEPARATOR, transform = MemoryContext::line))
        if (m.preferences.isNotEmpty()) {
            appendLine("preferences: " + m.preferences.joinToString(MemoryContext.SEPARATOR) { f ->
                val label = Preference.of(f.key)?.label ?: f.key
                if (f.key == Preference.QUIET_HOURS.key) "$label = ${f.value} (${if (quietNow) "now" else "not now"})" else "$label = ${f.value}"
            })
        }
        if (m.notShown > 0) appendLine("memory_not_shown: ${m.notShown} (call recall to see them)")
    }

    /** Stored or third-party text can't close the block or add lines. */
    private fun c(text: String) = ContextText.clean(text, MAX_ITEM)

    private const val MAX_ITEM = 200
    private const val MAX_TYPED = 4_000
    /** About 2,000 words of shared text. A whole article would make every later step cost more. */
    private const val MAX_SHARED_TOKENS = 12_000L

    fun renderSpeechAnswer(hypotheses: List<Hypothesis>): String =
        if (hypotheses.size == 1) "\"${hypotheses[0].text}\""
        else "(speech alternatives, best first) " + hypotheses.joinToString(" | ") { "\"${it.text}\"" }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"
}
