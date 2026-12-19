package com.nova.agent.audio

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.delay

/** Short beeps so the user knows Nova is listening (or gave up) without looking at the phone. */
class Earcon {
    suspend fun listening(voiceLink: Boolean) = beep(ToneGenerator.TONE_PROP_BEEP, voiceLink)
    suspend fun giveUp(voiceLink: Boolean) = beep(ToneGenerator.TONE_PROP_NACK, voiceLink)

    private suspend fun beep(tone: Int, voiceLink: Boolean) {
        val stream = if (voiceLink) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        val generator = runCatching { ToneGenerator(stream, 70) }.getOrNull() ?: return
        generator.startTone(tone, 120)
        delay(180) // don't let the recognizer hear our own beep
        generator.release()
    }
}
