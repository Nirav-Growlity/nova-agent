package com.nova.agent.voice.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nova.agent.core.EventLog
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Android's TextToSpeech with its best offline English voice. */
class AndroidVoice(context: Context, private val log: EventLog) {
    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, Continuation<Boolean>>()
    @Volatile private var voiceChosen = false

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

    /** Speaks and suspends until finished. Cancelling cuts the sound. */
    suspend fun speak(text: String, volume: Float, attributes: AudioAttributes): Boolean {
        if (!ready.await()) return false
        chooseVoice()
        tts.setAudioAttributes(attributes)
        val id = UUID.randomUUID().toString()
        return suspendCancellableCoroutine { cont ->
            pending[id] = cont
            cont.invokeOnCancellation { pending.remove(id); tts.stop() }
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) }
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) {
                log.error("TextToSpeech.speak failed")
                pending.remove(id)?.resume(false)
            }
        }
    }

    /** US English first (the engine's default for it), then a better installed voice if there is one. */
    private suspend fun chooseVoice() {
        if (voiceChosen) return
        withContext(Dispatchers.IO) { // listing voices asks the engine's process
            voiceChosen = true // here, so a stop just before this can't skip it for good
            tts.language = Locale.US
            // Some engines throw or return null here; the default voice is fine then.
            val voices = runCatching { tts.voices }.getOrNull().orEmpty().filterNotNull()
            val best = AndroidVoicePick.best(
                voices.map { v ->
                    InstalledVoice(
                        name = v.name, language = v.locale.language, country = v.locale.country, quality = v.quality,
                        needsNetwork = v.isNetworkConnectionRequired,
                        installed = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty(),
                    )
                },
                current = runCatching { tts.voice?.name }.getOrNull(),
            ) ?: return@withContext
            if (runCatching { tts.setVoice(voices.first { it.name == best }) }.getOrNull() == TextToSpeech.SUCCESS) {
                log.info("Android voice: $best")
            } else {
                tts.language = Locale.US
            }
        }
    }

    fun shutdown() = tts.shutdown()
}
