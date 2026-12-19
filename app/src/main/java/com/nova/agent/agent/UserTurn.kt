package com.nova.agent.agent

import com.nova.agent.audio.AudioMode
import com.nova.agent.context.Correction
import com.nova.agent.context.SavedPlace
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
        appendLine("saved_places: " + ctx.places.joinToString("; ") { "${it.name} = ${it.address}" }.ifEmpty { "none" })
        appendLine("contacts: " + ctx.contacts.joinToString(", ").ifEmpty { "none available" })
        if (ctx.learned.isNotEmpty()) {
            appendLine("learned_names: " + ctx.learned.joinToString("; ") { "\"${it.heard}\" = ${it.meant}" })
        }
        appendLine("installed_apps: " + ctx.apps.joinToString(", "))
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
                append("<typed>").append(input.text)
                input.shared?.let { append("\n<shared>\n").append(it).append("\n</shared>") }
                append("</typed>")
            }
        }
    }

    fun renderSpeechAnswer(hypotheses: List<Hypothesis>): String =
        if (hypotheses.size == 1) "\"${hypotheses[0].text}\""
        else "(speech alternatives, best first) " + hypotheses.joinToString(" | ") { "\"${it.text}\"" }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"
}
