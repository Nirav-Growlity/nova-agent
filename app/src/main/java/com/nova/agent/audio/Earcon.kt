package com.nova.agent.audio

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.delay

/** Short beeps so the user knows Nova is listening (or gave up) without looking at the phone. */
class Earcon {
    /** [quiet]: whisper mode or the silent media-button trigger. */
    suspend fun listening(voiceLink: Boolean, quiet: Boolean = false) = beep(ToneGenerator.TONE_PROP_BEEP, voiceLink, quiet)
    suspend fun giveUp(voiceLink: Boolean, quiet: Boolean = false) = beep(ToneGenerator.TONE_PROP_NACK, voiceLink, quiet)

    private suspend fun beep(tone: Int, voiceLink: Boolean, quiet: Boolean) {
        val stream = if (voiceLink) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        val generator = runCatching { ToneGenerator(stream, if (quiet) QUIET_VOLUME else VOLUME) }.getOrNull() ?: return
        generator.startTone(tone, 120)
        delay(180) // don't let the recognizer hear our own beep
        generator.release()
    }

    private companion object {
        const val VOLUME = 70
        const val QUIET_VOLUME = 20
    }
}
