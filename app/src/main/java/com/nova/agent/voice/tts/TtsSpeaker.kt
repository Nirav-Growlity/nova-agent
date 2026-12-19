package com.nova.agent.voice.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.core.EventLog
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine

/** Android TextToSpeech in a plain US accent, ducking other audio while it talks. */
class TtsSpeaker(context: Context, private val focus: AudioFocusController, private val log: EventLog) {
    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, Continuation<Boolean>>()
    @Volatile var isSpeaking = false
        private set

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) { pending.remove(utteranceId)?.resume(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { pending.remove(utteranceId)?.resume(false) }
            override fun onError(utteranceId: String, errorCode: Int) { pending.remove(utteranceId)?.resume(false) }
            override fun onStop(utteranceId: String, interrupted: Boolean) { pending.remove(utteranceId)?.resume(false) }
        })
    }

    /**
     * Speaks and suspends until finished. [voiceLink] = a Bluetooth voice (SCO) link is up, so we
     * speak on the communication path or the words would go to a suspended A2DP stream.
     */
    suspend fun speak(text: String, volume: Float = 1f, voiceLink: Boolean = false): Boolean {
        if (text.isBlank() || !ready.await()) return false
        tts.language = Locale.US
        tts.setAudioAttributes(
            if (voiceLink) AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            else focus.attributes
        )
        focus.duck()
        isSpeaking = true
        return try {
            val id = UUID.randomUUID().toString()
            suspendCancellableCoroutine { cont ->
                pending[id] = cont
                cont.invokeOnCancellation { pending.remove(id); tts.stop() }
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0.05f, 1f)) }
                if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) {
                    pending.remove(id)
                    log.error("TextToSpeech.speak failed")
                    cont.resume(false)
                }
            }
        } finally {
            isSpeaking = false
            focus.release()
        }
    }

    fun stop() { tts.stop() }

    fun shutdown() = tts.shutdown()
}
