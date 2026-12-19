package com.nova.agent.agent

import com.nova.agent.audio.AudioMode
import com.nova.agent.context.SavedPlace
import com.nova.agent.core.InputChannel
import com.nova.agent.voice.stt.Hypothesis

sealed class UserInput {
    data class Speech(val hypotheses: List<Hypothesis>) : UserInput()
    data class Typed(val text: String, val shared: String? = null) : UserInput()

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
    val places: List<SavedPlace>,
    val contacts: List<String>,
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
            "personal_content_aloud: " +
                if (ctx.audioMode == AudioMode.EARPHONE) "allowed (earphones)" else "ask first (phone speaker)"
        )
        appendLine("saved_places: " + ctx.places.joinToString("; ") { "${it.name} = ${it.address}" }.ifEmpty { "none" })
        appendLine("contacts: " + ctx.contacts.joinToString(", ").ifEmpty { "none available" })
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
