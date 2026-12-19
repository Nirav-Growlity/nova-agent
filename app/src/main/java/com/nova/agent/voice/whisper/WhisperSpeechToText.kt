package com.nova.agent.voice.whisper

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.voice.stt.Hypothesis
import com.nova.agent.voice.stt.SpeechToText
import com.nova.agent.voice.stt.SttRequest
import com.nova.agent.voice.stt.SttResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * On-device Whisper (sherpa-onnx, tiny.en int8) behind the [SpeechToText] seam. It transcribes
 * a clip that was already recorded ([SttRequest.clip]); it doesn't open the mic itself.
 *
 * The recognizer (~100 MB of native memory) loads on first use and stays loaded until [release],
 * which the pipeline calls when whisper state ends. Loading, decoding and releasing all hold one
 * mutex, so native memory is never freed under a running decode. A decode can't be interrupted:
 * cancelling the caller waits for the current clip (≈0.5–2 s) to finish.
 */
class WhisperSpeechToText(
    private val models: WhisperModelStore,
    private val log: EventLog,
) : SpeechToText {
    override val name = "Whisper tiny.en (on-device)"

    private val lock = Mutex()
    private var recognizer: OfflineRecognizer? = null

    val isAvailable: Boolean get() = models.isReady

    override suspend fun listen(request: SttRequest, onPartial: (String) -> Unit): SttResult {
        val clip = request.clip ?: return SttResult.Failed("Whisper needs a recorded clip")
        if (clip.isEmpty()) return SttResult.NoSpeech
        val paths = models.paths() ?: return SttResult.Failed("Whisper model not downloaded")
        return withContext(Dispatchers.Default) {
            lock.withLock {
                val engine = try {
                    recognizer ?: load(paths).also { recognizer = it }
                } catch (e: Throwable) { // native load errors arrive as UnsatisfiedLinkError / RuntimeException
                    log.error("Whisper failed to load: ${e.message}")
                    return@withLock SttResult.Failed("Whisper failed to load")
                }
                val gained = Gain.normalize(clip)
                val start = System.nanoTime()
                val stream = engine.createStream()
                val raw = try {
                    stream.acceptWaveform(gained.samples, request.audioSampleRate)
                    engine.decode(stream)
                    engine.getResult(stream).text
                } finally {
                    stream.release()
                }
                log.add(NovaEvent.Stage("whisper decode (gain +%.0f dB)".format(gained.gainDb), (System.nanoTime() - start) / 1_000_000))
                val text = WhisperText.clean(raw)
                if (text == null) SttResult.NoSpeech else SttResult.Heard(listOf(Hypothesis(text, null)), name)
            }
        }
    }

    /** Loads the model ahead of time (e.g. while the user is still whispering). */
    suspend fun warmUp() {
        val paths = models.paths() ?: return
        withContext(Dispatchers.Default) {
            lock.withLock {
                if (recognizer == null) {
                    try { recognizer = load(paths) } catch (e: Throwable) { log.error("Whisper failed to load: ${e.message}") }
                }
            }
        }
    }

    /** Frees the native model. Waits for a running decode. */
    suspend fun release() {
        lock.withLock {
            recognizer?.release()
            if (recognizer != null) log.info("Whisper model unloaded")
            recognizer = null
        }
    }

    private fun load(paths: WhisperModelStore.Paths): OfflineRecognizer {
        val start = System.nanoTime()
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = paths.encoder,
                    decoder = paths.decoder,
                    language = "en",
                    task = "transcribe",
                ),
                tokens = paths.tokens,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        // No AssetManager: the model lives in app storage, not in the APK.
        return OfflineRecognizer(config = config).also {
            log.add(NovaEvent.Stage("whisper load", (System.nanoTime() - start) / 1_000_000))
        }
    }
}
