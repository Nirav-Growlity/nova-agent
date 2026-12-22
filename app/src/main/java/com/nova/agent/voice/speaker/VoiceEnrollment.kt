package com.nova.agent.voice.speaker

import com.nova.agent.audio.AudioCapture
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.MicRouter
import com.nova.agent.core.EventLog
import com.nova.agent.voice.whisper.AudioFeatures
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

/**
 * Records one voiceprint ([VoiceprintEnroller] does the maths). The caller pauses the wake word first
 * (NovaPipeline.withMicPaused), because only one capture can hold the mic.
 */
class VoiceEnrollment(
    private val model: SpeakerModel,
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
    suspend fun run(kind: VoiceProfileKind, onProgress: (Progress) -> Unit): Outcome =
        when (val result = model.use { record(kind, VoiceprintEnroller(it), onProgress) }) {
            is SpeakerModel.Result.Ok -> result.value
            is SpeakerModel.Result.Unavailable -> Outcome.Failed("The voice check couldn't start (${result.reason}).")
        }

    private suspend fun record(kind: VoiceProfileKind, enroller: VoiceprintEnroller, onProgress: (Progress) -> Unit): Outcome {
        val frames = Channel<ShortArray>(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        var capture: AudioCapture? = null
        focus.exclusive()
        try {
            val mic = when (val opened = voiceMic.open(kind.mic, SpeakerModel.SAMPLE_RATE, AudioFeatures.FRAME) { frames.trySend(it) }) {
                is VoiceMic.Opened.Failed -> return Outcome.Failed(opened.message)
                is VoiceMic.Opened.Ok -> opened.capture
            }
            capture = mic
            val failure = withTimeout(MAX_ENROLL_MS) { feed(enroller, frames, mic, kind, onProgress) }
            if (failure != null) return Outcome.Failed(failure)
            val print = enroller.finish()
                ?: return Outcome.Failed("That didn't sound like one clear voice. Try again somewhere quieter, with nobody else talking.")
            store.save(kind, print)
            log.info("Voiceprint saved: ${kind.title}")
            return Outcome.Saved
        } catch (e: TimeoutCancellationException) {
            return Outcome.Failed("That took too long. Try again somewhere quieter, a little closer to the mic.")
        } finally {
            capture?.stop()
            frames.close()
            focus.release()
            micRouter.releaseHeadsetLink()
        }
    }

    /** Feeds frames until 100 %. Returns an error message, or null when done. */
    private suspend fun feed(
        enroller: VoiceprintEnroller,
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
            enroller.offer(frame)
            val next = enroller.percent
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
            if (enroller.done) return null
        }
        return "Recording stopped."
    }

    private companion object {
        const val MAX_ENROLL_MS = 3 * 60_000L
        const val STALL_HINT_MS = 5_000L
    }
}
