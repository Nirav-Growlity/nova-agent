package com.nova.agent.voice.stt

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.voice.whisper.Gain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Nova's own speech recognition (sherpa-onnx, [ListenModel]) behind the [SpeechToText] seam. It
 * transcribes a clip that was already recorded ([SttRequest.clip]); it doesn't open the mic itself.
 *
 * The recognizer (about 200 MB of memory) loads when a request starts and is freed after [IDLE_MS]
 * without one. Loading, decoding and freeing all hold one mutex, so native memory is never freed
 * under a running decode. A decode can't be interrupted: cancelling the caller waits for the
 * current clip (well under a second) to finish.
 */
class OnDeviceSpeechToText(
    private val models: ListenModelStore,
    private val scope: CoroutineScope,
    private val log: EventLog,
) : SpeechToText {
    override val name = "Parakeet (on-device)"

    private val lock = Mutex()
    private var recognizer: OfflineRecognizer? = null
    private var idle: Job? = null

    val isAvailable: Boolean get() = models.isReady

    override suspend fun listen(request: SttRequest, onPartial: (String) -> Unit): SttResult {
        val clip = request.clip ?: return SttResult.Failed("needs a recorded clip")
        if (clip.isEmpty()) return SttResult.NoSpeech
        val text = try {
            transcribe(clip, request.audioSampleRate)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return SttResult.Failed(e.message ?: "speech model failed")
        }
        return if (text.none { it.isLetterOrDigit() }) SttResult.NoSpeech else SttResult.Heard(listOf(Hypothesis(text, null)), name)
    }

    /** The words in [clip], or an empty string. Throws when the model can't be used. [quiet]: no Debug line. */
    suspend fun transcribe(clip: ShortArray, sampleRate: Int = 16_000, quiet: Boolean = false): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val engine = load()
            // Quiet speech (whispers) sits far below the level the model was trained on.
            val gained = Gain.normalize(clip)
            val start = System.nanoTime()
            val stream = engine.createStream()
            try {
                stream.acceptWaveform(gained.samples, sampleRate)
                engine.decode(stream)
                engine.getResult(stream).text.trim()
            } finally {
                stream.release()
                if (!quiet) log.add(NovaEvent.Stage("decode %.1f s (gain +%.0f dB)".format(clip.size / sampleRate.toFloat(), gained.gainDb), (System.nanoTime() - start) / 1_000_000))
                freeWhenIdle()
            }
        }
    }

    /** Loads the model ahead of time (while the user is still talking). */
    suspend fun warmUp() {
        if (!isAvailable) return
        withContext(Dispatchers.Default) {
            lock.withLock {
                try { load(); freeWhenIdle() } catch (e: Exception) { log.error("Speech model: ${e.message}") }
            }
        }
    }

    /** Frees the native model. Waits for a running decode. */
    suspend fun release() = lock.withLock { free() }

    /** Frees the model and deletes its files, without a load slipping in between. */
    suspend fun deleteModel() = lock.withLock { free(); models.delete() }

    private fun free() {
        recognizer?.release()
        if (recognizer != null) log.info("Speech model unloaded")
        recognizer = null
    }

    @Synchronized
    private fun freeWhenIdle() {
        idle?.cancel()
        idle = scope.launch { delay(IDLE_MS); release() }
    }

    /** Hold [lock]. */
    private fun load(): OfflineRecognizer {
        recognizer?.let { return it }
        val paths = models.paths() ?: throw IllegalStateException("speech model not downloaded")
        val start = System.nanoTime()
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = paths.encoder, decoder = paths.decoder, joiner = paths.joiner),
                tokens = paths.tokens,
                modelType = "nemo_transducer",
                numThreads = THREADS,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        return try {
            // No AssetManager: the model lives in app storage, not in the APK.
            OfflineRecognizer(config = config)
        } catch (e: Throwable) { // native load errors arrive as UnsatisfiedLinkError / RuntimeException
            throw IllegalStateException("speech model failed to load: ${e.message}")
        }.also {
            recognizer = it
            log.add(NovaEvent.Stage("speech model load", (System.nanoTime() - start) / 1_000_000))
        }
    }

    private companion object {
        const val IDLE_MS = 3 * 60_000L
        const val THREADS = 4
    }
}
