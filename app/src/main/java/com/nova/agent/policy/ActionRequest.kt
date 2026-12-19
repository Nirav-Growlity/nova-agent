package com.nova.agent.policy

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel

/**
 * Everything ActionPolicy needs to know about one concrete action. Tools fill in what applies:
 * M1 intents set the package/app; M5 accessibility taps will set [uiTexts] and field details.
 */
data class ActionRequest(
    val toolName: String,
    val declaredTier: ActionTier,
    /** Exactly what will happen, in words the user hears: "start navigation to Phoenix Mall". */
    val summary: String,
    val targetPackage: String? = null,
    val targetAppLabel: String? = null,
    /** Text, content description and view id of the UI element to tap or type into. */
    val uiTexts: List<String> = emptyList(),
    /** Hint text, view id and label of an input field. */
    val fieldHints: List<String> = emptyList(),
    val isPasswordField: Boolean = false,
)

/** Who is asking, and in what situation. */
data class PolicyContext(
    val channel: InputChannel,
    val audioMode: AudioMode,
    val deviceLocked: Boolean,
    /** 0..1 from SpeakerVerifier. Text channels pass 1.0 (no voice to verify). */
    val speakerConfidence: Float,
    val whisper: Boolean = false,
)

sealed class PolicyDecision {
    abstract val reason: String

    data class Allow(override val reason: String) : PolicyDecision()

    data class Confirm(
        /** Question naming exactly what will happen. */
        val prompt: String,
        /** Phone mode: the phone must be unlocked before Nova may act. */
        val requireUnlock: Boolean,
        override val reason: String,
    ) : PolicyDecision()

    data class Deny(
        /** What Nova tells the user. */
        val message: String,
        override val reason: String,
        val forbidden: Boolean,
    ) : PolicyDecision()
}
