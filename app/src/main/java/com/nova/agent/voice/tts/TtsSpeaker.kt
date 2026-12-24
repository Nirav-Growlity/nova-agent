package com.nova.agent.voice.tts

import android.media.AudioAttributes
import android.os.SystemClock
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.core.EventLog
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/**
 * Nova's voice: the downloaded one when it's there and well ([VoiceChoice]), otherwise Android's,
 * ducking other audio while it talks. If the downloaded voice fails partway, Android's finishes
 * the reply.
 */
class TtsSpeaker(
    private val focus: AudioFocusController,
    private val nova: NovaVoice,
    private val android: AndroidVoice,
    private val modelReady: () -> Boolean,
    private val picked: () -> SpeakingVoice,
    private val log: EventLog,
) {
    val choice = VoiceChoice(now = SystemClock::elapsedRealtime) // also counts while the phone sleeps
    private val current = AtomicReference<Job?>(null)
    val isSpeaking: Boolean get() = current.get() != null

    /** Loads the downloaded voice early, so the first word doesn't wait for it. */
    fun warmUp() {
        if (choice.next(picked(), modelReady()) == VoiceEngine.NOVA) nova.warmUp()
    }

    /**
     * Speaks and suspends until finished; false = stopped or failed. A new call cuts off the one
     * before it. [voiceLink] = a Bluetooth voice (SCO) link is up, so we speak on the communication
     * path or the words would go to a suspended A2DP stream. [voice] overrides the picked voice.
     */
    suspend fun speak(text: String, volume: Float = 1f, voiceLink: Boolean = false, voice: SpeakingVoice = picked()): Boolean {
        if (text.isBlank()) return false
        val attributes = if (voiceLink) AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        else focus.attributes
        return supervisorScope {
            val job = async(Dispatchers.Default, CoroutineStart.LAZY) { say(text, volume.coerceIn(0.05f, 1f), attributes, voice) }
            current.getAndSet(job)?.cancel()
            nova.hold(false)
            focus.duck()
            try {
                job.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // the caller was cancelled, not just the speech
                false
            } finally {
                // A newer reply that cut this one off keeps the focus.
                if (current.compareAndSet(job, null)) focus.release()
            }
        }
    }

    private suspend fun say(text: String, volume: Float, attributes: AudioAttributes, voice: SpeakingVoice): Boolean {
        var rest = text
        if (choice.next(voice, modelReady()) == VoiceEngine.NOVA) {
            val pieces = SpeechText.split(text)
            if (pieces.isEmpty()) return false
            try {
                nova.speak(pieces, voice, volume, attributes)
                choice.worked()
                return true
            } catch (e: NovaVoice.Interrupted) {
                if (e.voiceFailed) choice.trouble()
                log.error("Speaking voice ${e.message}; using Android's voice" + if (choice.resting.value) " for a while" else "")
                rest = pieces.drop(e.next).joinToString(" ")
                if (rest.isEmpty()) return true
            }
        }
        return android.speak(rest, volume, attributes)
    }

    /**
     * Holds the sound (someone may be talking over it) or lets it go on where it stopped. Android's
     * own voice can't pause and keeps talking.
     */
    fun hold(on: Boolean) = nova.hold(on)

    /** Cuts the sound at once; the waiting [speak] returns false. The focus is free when this returns. */
    fun stop() {
        val job = current.getAndSet(null) ?: return
        job.cancel()
        focus.release()
    }

    fun shutdown() { stop(); android.shutdown() }
}
