package com.nova.agent.pipeline

import com.nova.agent.audio.AudioMode

/** How loud a reply may be, as a pure function so it's unit-tested. */
object WhisperRouting {
    /** Earphone volume for replies to a whisper: audible in the ear, not to people nearby. */
    const val WHISPER_TTS_VOLUME = 0.3f

    /** Phone-speaker volume cap during the user's quiet hours (M6). */
    const val QUIET_HOURS_VOLUME = 0.3f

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
