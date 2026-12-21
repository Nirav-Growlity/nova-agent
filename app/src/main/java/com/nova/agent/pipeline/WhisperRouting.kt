package com.nova.agent.pipeline

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel

/** How one listen step gets its transcript. */
enum class ListenRoute {
    /** Android SpeechRecognizer, DIRECT or SHARED audio (M1). */
    RECOGNIZER,

    /** Nova records the utterance itself, then on-device Whisper transcribes it (M3). */
    RECORD_FIRST,
}

/** The whisper-mode decisions, as pure functions so they're unit-tested. */
object WhisperRouting {
    /** Earphone volume for replies to a whisper: audible in the ear, not to people nearby. */
    const val WHISPER_TTS_VOLUME = 0.3f

    /** Phone-speaker volume cap during the user's quiet hours (M6). */
    const val QUIET_HOURS_VOLUME = 0.3f

    /**
     * Record-first needs the Whisper model and whisper detection switched on. Then:
     * - media button: always (it's the silent trigger, so assume the user may whisper);
     * - wake word: only if the wake phrase itself was whispered;
     * - push-to-talk and follow-ups: if this conversation was whispered or whisper state is on.
     */
    fun route(
        channel: InputChannel,
        conversationWhispered: Boolean,
        whisperState: Boolean,
        whisperReady: Boolean,
        detectionOn: Boolean,
    ): ListenRoute {
        if (!detectionOn || !whisperReady) return ListenRoute.RECOGNIZER
        val recordFirst = when (channel) {
            InputChannel.VOICE_MEDIA_BUTTON -> true
            InputChannel.VOICE_WAKE_WORD -> conversationWhispered
            else -> conversationWhispered || whisperState
        }
        return if (recordFirst) ListenRoute.RECORD_FIRST else ListenRoute.RECOGNIZER
    }

    /**
     * TTS volume for a reply, or null for text only. A whispered request gets a quiet voice in
     * the earphones and no voice at all from the phone speaker (the reply shows in the
     * notification and chat instead). In quiet hours the phone speaker is capped at
     * [QUIET_HOURS_VOLUME]; earphones are unchanged.
     */
    fun replyVolume(mode: AudioMode, whispered: Boolean, phoneVolume: Float, quietHours: Boolean = false): Float? = when {
        !whispered -> if (mode == AudioMode.PHONE) {
            if (quietHours) minOf(phoneVolume, QUIET_HOURS_VOLUME) else phoneVolume
        } else 1f
        mode == AudioMode.EARPHONE -> WHISPER_TTS_VOLUME
        else -> null
    }
}
