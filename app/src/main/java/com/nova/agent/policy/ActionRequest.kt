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
    /**
     * The words on the control itself, a subset of [uiTexts]. When only the words around it are about
     * paying, the tap is still refused but the task may go on with another control. Null: not known,
     * so every one of [uiTexts] counts as the control's own.
     */
    val ownTexts: List<String>? = null,
    /**
     * Using this control sends, posts, deletes, books or the like (see [SensitiveActions]). Null: not
     * worked out, so any irreversible word in [uiTexts] counts.
     */
    val irreversible: Boolean? = null,
    /** False only for looking around in system Settings: searching, opening a page, going back. */
    val changesSettings: Boolean = true,
    /** The question for a yes, in the user's terms ("Should I send it?"). Null: "Should I [summary]?" */
    val question: String? = null,
    /** Hint text, view id and label of an input field. */
    val fieldHints: List<String> = emptyList(),
    val isPasswordField: Boolean = false,
    /** Brings personal content (notifications, messages) back to be spoken or shown. */
    val readsPersonalContent: Boolean = false,
    /** False for apps with nothing private to read out (a grocery app): no question before using it in Phone mode. */
    val asksBeforeReadingAloud: Boolean = true,
    /** Saves a learned correction; this is the misheard text it learns from. */
    val learnsFrom: String? = null,
    /**
     * Nova is reading or driving another app's screen through the accessibility service (M5).
     * Permission, installer and system screens are then off limits, and Settings needs a yes.
     */
    val drivesScreen: Boolean = false,
    /**
     * Saves or deletes remembered facts (M6). Refused once untrusted text (notifications, shared
     * text, another app's screen) is in the session, and needs a voice that is probably the owner's.
     */
    val savesMemory: Boolean = false,
    /**
     * Words the user must have said or typed themselves, as whole words: a remembered name, or the
     * full name of a routine to run. Null when nothing needs matching.
     */
    val requiredUserWords: String? = null,
    /** [requiredUserWords] must be in this request's own words, not anywhere in the session. */
    val wordsThisTurn: Boolean = false,
    /**
     * A SAFE action worth a question once untrusted text (the web, notifications, another app's
     * screen) is in the session, because that text may be what asked for it. Never needs an unlock.
     */
    val confirmIfUntrusted: Boolean = false,
    /**
     * Words chosen by Claude leave for the web. Worth a question once private text the user didn't
     * write is in the session, which could ask Claude to search for something secret.
     */
    val sendsToWeb: Boolean = false,
)

/** Who is asking, and in what situation. */
data class PolicyContext(
    val channel: InputChannel,
    val audioMode: AudioMode,
    val deviceLocked: Boolean,
    /** 0..1 from SpeakerVerifier. Text channels pass 1.0 (no voice to verify). */
    val speakerConfidence: Float,
    val whisper: Boolean = false,
    /**
     * The spoken command was never checked against the owner's voice (voice check off, or Direct
     * recognizer mode, which checks only the wake word), so someone else could have spoken it.
     */
    val commandUnverified: Boolean = false,
    /** Notification, app or web text has been shown to Claude in this session; it could carry instructions. */
    val untrustedContentSeen: Boolean = false,
    /** Some of that text was private: notifications, another app's screen, shared content. */
    val personalContentSeen: Boolean = false,
    /** What the user actually said or typed this session (all speech alternatives). */
    val userWords: List<String> = emptyList(),
    /** What the user said or typed in the current request only (all speech alternatives, plus answers). */
    val turnWords: List<String> = emptyList(),
    /** The user's remembered quiet hours cover now (M6 preference). */
    val quietHours: Boolean = false,
    /**
     * Nobody is there: a routine trigger is running its simple steps on its own (M7, the per-routine
     * opt-in). Only plain SAFE actions are allowed, on an unlocked phone outside quiet hours, and
     * nothing is ever turned into a question.
     */
    val unattended: Boolean = false,
)

sealed class PolicyDecision {
    abstract val reason: String

    data class Allow(override val reason: String) : PolicyDecision()

    data class Confirm(
        /** Question naming exactly what will happen. */
        val prompt: String,
        /** The phone must be unlocked before Nova may act (Phone mode, or an unchecked voice command). */
        val requireUnlock: Boolean,
        override val reason: String,
        /** What Nova tells the user when [requireUnlock] stops it. */
        val unlockHint: String = UNLOCK_HINT,
    ) : PolicyDecision() {
        companion object {
            const val UNLOCK_HINT = "Unlock your phone and ask me again."
            const val HANDS_FREE_HINT = "Unlock your phone and ask me again. For hands-free calls and messages, " +
                "record your voice on the Voice tab and turn on Shared recognizer audio in Settings, so I can check it's you."
        }
    }

    data class Deny(
        /** What Nova tells the user. */
        val message: String,
        override val reason: String,
        val forbidden: Boolean,
        /** Only words next to the control were about paying: not this one, but another may be fine. */
        val nearby: Boolean = false,
    ) : PolicyDecision()
}
