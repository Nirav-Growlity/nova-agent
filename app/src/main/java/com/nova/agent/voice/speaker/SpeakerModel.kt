package com.nova.agent.voice.speaker

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the one speaker model (sherpa-onnx, bundled in the APK, so there is no key, account or
 * download that could be missing).
 *
 *  - Wake checks, command checks, enrollment and the Voice tab test can overlap, so every call
 *    goes through one mutex.
 *  - It loads on first use ([warmUp] loads it ahead of the first wake word) and stays loaded.
 *  - A failure is an [Result.Unavailable], which callers turn into "unverified", never "owner".
 */
class SpeakerModel(private val context: Context, private val log: EventLog) {
    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        data class Unavailable(val reason: String) : Result<Nothing>()
    }

    private val mutex = Mutex()
    private var extractor: SpeakerEmbeddingExtractor? = null
    private var retryAt = 0L

    private inner class Embedder(private val model: SpeakerEmbeddingExtractor) : VoiceEmbedder {
        override val modelId = MODEL_ID

        override fun embed(audio: ShortArray): FloatArray? {
            val stream = model.createStream()
            try {
                stream.acceptWaveform(FloatArray(audio.size) { audio[it] / 32768f }, SAMPLE_RATE)
                stream.inputFinished()
                if (!model.isReady(stream)) return null
                return Vectors.normalized(model.compute(stream))
            } finally {
                stream.release()
            }
        }
    }

    /** Runs [block] with the loaded model on a background thread, one caller at a time. */
    suspend fun <T> use(block: suspend (VoiceEmbedder) -> T): Result<T> = mutex.withLock {
        withContext(Dispatchers.Default) {
            val model = extractor ?: when (val loaded = load()) {
                is Result.Ok -> loaded.value
                is Result.Unavailable -> return@withContext loaded
            }
            try {
                Result.Ok(block(Embedder(model)))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.error("Voice model: ${e.javaClass.simpleName}: ${e.message}")
                Result.Unavailable(e.javaClass.simpleName)
            }
        }
    }

    suspend fun warmUp() { use { } }

    private fun load(): Result<SpeakerEmbeddingExtractor> {
        val now = System.currentTimeMillis()
        if (now < retryAt) return Result.Unavailable("model failed to load; retrying in ${(retryAt - now) / 1000} s")
        return try {
            // sherpa-onnx ends the whole process if the file is missing, so look first.
            context.assets.open(ASSET).close()
            val start = System.nanoTime()
            val model = SpeakerEmbeddingExtractor(context.assets, SpeakerEmbeddingExtractorConfig(model = ASSET, numThreads = 2, debug = false, provider = "cpu"))
            extractor = model
            log.add(NovaEvent.Stage("voice model load", (System.nanoTime() - start) / 1_000_000))
            Result.Ok(model)
        } catch (e: Throwable) { // native load errors arrive as UnsatisfiedLinkError / RuntimeException
            retryAt = now + RETRY_MS
            log.error("Voice model failed to load: ${e.javaClass.simpleName}: ${e.message}")
            Result.Unavailable("model failed to load (${e.javaClass.simpleName})")
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val ASSET = "speaker/campplus_en_voxceleb.onnx"
        /** Stored in every voiceprint. Change it with the model, and old voiceprints ask to be redone. */
        const val MODEL_ID = "3dspeaker-campplus-en-voxceleb-16k"
        private const val RETRY_MS = 30_000L
    }
}
