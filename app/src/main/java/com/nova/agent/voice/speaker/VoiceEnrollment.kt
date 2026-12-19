package com.nova.agent.voice.speaker

import ai.picovoice.eagle.EagleException
import ai.picovoice.eagle.EagleProfiler
import android.content.Context
import com.nova.agent.audio.AudioCapture
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.MicRouter
import com.nova.agent.core.EventLog
import com.nova.agent.security.Secret
import com.nova.agent.security.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Records one voiceprint with Eagle's profiler. The caller pauses the wake word first
 * (NovaPipeline.withMicPaused), because only one capture can hold the mic.
 */
class VoiceEnrollment(
    private val context: Context,
    private val secrets: SecretStore,
    private val store: VoiceProfileStore,
    private val voiceMic: VoiceMic,
    private val micRouter: MicRouter,
    private val focus: AudioFocusController,
    private val log: EventLog,
) {
    data class Progress(val percent: Float, val hint: String? = null)

    sealed class Outcome {
        data object Saved : Outcome()
        data class Failed(val message: String) : Outcome()
    }

    /** [onProgress] is called from a background thread. */
    suspend fun run(kind: VoiceProfileKind, onProgress: (Progress) -> Unit): Outcome {
        val key = secrets.get(Secret.PICOVOICE_ACCESS_KEY)
            ?: return Outcome.Failed("Add your Picovoice AccessKey in Settings first.")
        val profiler = try {
            withContext(Dispatchers.Default) {
                EagleProfiler.Builder()
                    .setAccessKey(key)
                    // Whispers have little voicing; at the default 0.3 the profiler hears "no voice".
                    .setVoiceThreshold(if (kind.style == VoiceStyle.WHISPER) WHISPER_VOICE_THRESHOLD else NORMAL_VOICE_THRESHOLD)
                    .build(context)
            }
        } catch (e: EagleException) {
            log.error("Eagle profiler init failed: ${e.javaClass.simpleName}: ${redact(e.message, key)}")
            return Outcome.Failed("Eagle couldn't start (${e.javaClass.simpleName}). Check the AccessKey and your connection.")
        }

        val frames = Channel<ShortArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        var capture: AudioCapture? = null
        focus.exclusive()
        try {
            val mic = when (val opened = voiceMic.open(kind.mic, profiler.sampleRate, profiler.frameLength) { frames.trySend(it) }) {
                is VoiceMic.Opened.Failed -> return Outcome.Failed(opened.message)
                is VoiceMic.Opened.Ok -> opened.capture
            }
            capture = mic
            val failure = withContext(Dispatchers.Default) {
                withTimeout(MAX_ENROLL_MS) { feed(profiler, frames, mic, kind, onProgress) }
            }
            if (failure != null) return Outcome.Failed(failure)
            val print = withContext(Dispatchers.Default) {
                profiler.flush()
                val profile = profiler.export()
                try {
                    VoiceprintFormat.Voiceprint(profiler.version, profile.bytes)
                } finally {
                    profile.delete()
                }
            }
            store.save(kind, print)
            log.info("Voiceprint saved: ${kind.title} (Eagle ${print.eagleVersion})")
            return Outcome.Saved
        } catch (e: TimeoutCancellationException) {
            return Outcome.Failed("That took too long. Try again somewhere quieter, a little closer to the mic.")
        } catch (e: EagleException) {
            log.error("Eagle enrollment failed: ${e.javaClass.simpleName}: ${redact(e.message, key)}")
            return Outcome.Failed("Eagle stopped with an error (${e.javaClass.simpleName}).")
        } finally {
            capture?.stop()
            frames.close()
            profiler.delete()
            focus.release()
            micRouter.releaseHeadsetLink()
        }
    }

    /** Feeds frames until 100 %. Returns an error message, or null when done. */
    private suspend fun feed(
        profiler: EagleProfiler,
        frames: Channel<ShortArray>,
        capture: AudioCapture,
        kind: VoiceProfileKind,
        onProgress: (Progress) -> Unit,
    ): String? {
        var percent = 0f
        var lastGain = System.currentTimeMillis()
        for (frame in frames) {
            // A call or a system hotword can take the mic; we'd be enrolling silence.
            if (capture.silenced) return "Another app took the microphone (a call or another assistant). Try again."
            val next = profiler.enroll(frame)
            val now = System.currentTimeMillis()
            if (next > percent + 0.5f) lastGain = now
            percent = next
            val stalled = now - lastGain > STALL_HINT_MS
            onProgress(
                Progress(
                    percent = percent.coerceIn(0f, 100f),
                    hint = when {
                        !stalled -> null
                        kind.style == VoiceStyle.WHISPER -> "Keep whispering, a little closer to the mic."
                        else -> "Keep reading, a little louder."
                    },
                )
            )
            if (percent >= 100f) return null
        }
        return "Recording stopped."
    }

    private companion object {
        const val NORMAL_VOICE_THRESHOLD = 0.3f
        const val WHISPER_VOICE_THRESHOLD = 0.1f
        const val MAX_ENROLL_MS = 3 * 60_000L
        const val STALL_HINT_MS = 4_000L
    }
}
