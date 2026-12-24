package com.nova.agent.voice.stt

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.nova.agent.core.EventLog
import com.nova.agent.voice.whisper.AudioFeatures

/** How likely it is that a frame is someone talking, 0 to 1; null when that can't be told. */
fun interface SpeechOdds {
    fun of(frame: ShortArray): Float?
}

/**
 * Tells speech from noise (Silero VAD, MIT, 0.6 MB inside the APK, run by sherpa-onnx). Loudness
 * alone takes a fan or a passing car for a voice. It remembers what it heard, so [restart] it for
 * each recording. One stays loaded: it is tiny. If it can't load, it answers null and the
 * caller goes by loudness.
 */
class SpeechDetector(private val context: Context, private val log: EventLog) : SpeechOdds {
    private var vad: Vad? = null
    private var tried = false

    /** Loads on first use; call it off the main thread. */
    @Synchronized
    fun restart() {
        if (!tried) {
            tried = true
            vad = load()
        }
        vad?.reset()
    }

    @Synchronized
    override fun of(frame: ShortArray): Float? {
        val v = vad ?: return null
        if (frame.size != AudioFeatures.FRAME) return null
        return v.compute(FloatArray(frame.size) { frame[it] / 32768f })
    }

    private fun load(): Vad? = try {
        // sherpa-onnx ends the whole process if the file is missing, so look first.
        context.assets.open(ASSET).close()
        Vad(context.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = ASSET, windowSize = AudioFeatures.FRAME), sampleRate = 16_000, numThreads = 1))
    } catch (e: Throwable) { // native load errors arrive as UnsatisfiedLinkError
        log.error("Speech detector failed to load (${e.javaClass.simpleName}); going by loudness")
        null
    }

    private companion object { const val ASSET = "vad/silero_vad.onnx" }
}
