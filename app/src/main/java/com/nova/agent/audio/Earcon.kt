package com.nova.agent.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Short sounds so the user knows Nova is listening (or gave up) without looking at the phone. */
class Earcon {
    /** [quiet]: whisper mode or the silent media-button trigger. */
    suspend fun listening(voiceLink: Boolean, quiet: Boolean = false) =
        if (voiceLink) chime(Chime.listening(quiet)) else beep(ToneGenerator.TONE_PROP_BEEP, quiet)

    suspend fun giveUp(voiceLink: Boolean, quiet: Boolean = false) =
        if (voiceLink) chime(Chime.giveUp(quiet)) else beep(ToneGenerator.TONE_PROP_NACK, quiet)

    private suspend fun beep(tone: Int, quiet: Boolean) {
        val generator = runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, if (quiet) QUIET_VOLUME else VOLUME)
        }.getOrNull() ?: return
        generator.startTone(tone, 120)
        delay(180) // don't let the recognizer hear our own beep
        generator.release()
    }

    /** Bluetooth voice link: played on the path Nova speaks on (see TtsSpeaker), until it has been heard. */
    private suspend fun chime(pcm: ShortArray) {
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(Chime.SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
        }.getOrNull() ?: return
        try {
            if (track.write(pcm, 0, pcm.size) != pcm.size) return
            track.play()
            withTimeoutOrNull(pcm.size * 1000L / Chime.SAMPLE_RATE + STALL_MS) {
                while (track.playbackHeadPosition < pcm.size) delay(TICK_MS)
            }
            delay(TAIL_MS) // still on its way to the earbuds; the recognizer mustn't hear it
        } catch (e: IllegalStateException) {
            return // no sound, but the request goes on
        } finally {
            track.release()
        }
    }

    private companion object {
        const val VOLUME = 70
        const val QUIET_VOLUME = 20
        const val TICK_MS = 20L
        const val TAIL_MS = 100L
        const val STALL_MS = 700L
    }
}
