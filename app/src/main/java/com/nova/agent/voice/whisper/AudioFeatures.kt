package com.nova.agent.voice.whisper

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Per-frame measurements for whisper detection, endpointing and gain. Pure functions over
 * PCM16 so they run in unit tests.
 */
object AudioFeatures {
    /** 32 ms at 16 kHz: the wake word's frame length, so live frames and recorded clips line up. */
    const val FRAME = 512

    /** Level reported for digital silence instead of -infinity. */
    const val SILENCE_DB = -96.0

    /** One analysed frame: loudness in dBFS and voicing strength (0 = noise, 1 = perfectly periodic). */
    data class Frame(val db: Double, val voicing: Double)

    /** RMS level of `audio[from, from + length)` in dBFS (0 = full-scale square wave). */
    fun dbfs(audio: ShortArray, from: Int = 0, length: Int = audio.size - from): Double {
        if (length <= 0) return SILENCE_DB
        var sum = 0.0
        for (i in from until from + length) {
            val s = audio[i] / 32768.0
            sum += s * s
        }
        val rms = sqrt(sum / length)
        return if (rms <= 0.0) SILENCE_DB else (20 * log10(rms)).coerceAtLeast(SILENCE_DB)
    }

    /**
     * Voicing: the highest normalized autocorrelation at lags covering a 70–400 Hz pitch.
     * Voiced speech (vocal folds vibrating) repeats every pitch period and scores high;
     * whispered speech is turbulent air with no pitch and scores low.
     */
    fun voicing(audio: ShortArray, from: Int, length: Int, sampleRate: Int): Double {
        val minLag = sampleRate / MAX_PITCH_HZ
        val maxLag = sampleRate / MIN_PITCH_HZ
        if (length <= maxLag + minLag) return 0.0
        // Remove DC so a constant offset doesn't look periodic.
        var mean = 0.0
        for (i in from until from + length) mean += audio[i]
        mean /= length
        val x = DoubleArray(length) { audio[from + it] - mean }

        var best = 0.0
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var energyA = 0.0
            var energyB = 0.0
            for (n in 0 until length - lag) {
                val a = x[n]
                val b = x[n + lag]
                cross += a * b
                energyA += a * a
                energyB += b * b
            }
            val denominator = sqrt(energyA * energyB)
            if (denominator > 0.0) best = maxOf(best, cross / denominator)
        }
        return best
    }

    /** Splits [audio] into whole [FRAME]-sized frames (a short tail is ignored). */
    fun analyze(audio: ShortArray, sampleRate: Int, withVoicing: Boolean = true): List<Frame> =
        (0 until audio.size / FRAME).map { i ->
            val from = i * FRAME
            Frame(
                db = dbfs(audio, from, FRAME),
                voicing = if (withVoicing) voicing(audio, from, FRAME, sampleRate) else 0.0,
            )
        }

    /** The value below which [fraction] of [values] fall (nearest rank). */
    fun quantile(values: List<Double>, fraction: Double): Double {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val index = (fraction * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    private const val MIN_PITCH_HZ = 70
    private const val MAX_PITCH_HZ = 400
}
