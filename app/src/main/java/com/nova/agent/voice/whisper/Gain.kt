package com.nova.agent.voice.whisper

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Automatic gain for recorded clips before Whisper transcribes them. A whisper often sits around
 * -45 dBFS; Whisper was trained on normally loud audio, so it does better at about -20 dBFS.
 *
 * The level is measured on the loud part of the clip (frames within [SPEECH_RANGE_DB] of the
 * loudest), so leading and trailing silence don't make it over-amplify. Gain is never negative
 * and never more than [maxGainDb], and peaks are soft-limited instead of clipped.
 */
object Gain {
    const val TARGET_DB = -20.0
    const val MAX_GAIN_DB = 30.0
    private const val SPEECH_RANGE_DB = 15.0
    private const val KNEE = 0.5f

    data class Result(val samples: FloatArray, val gainDb: Double)

    /** Returns samples scaled to [-1, 1] floats (the format sherpa-onnx takes). */
    fun normalize(
        audio: ShortArray,
        targetDb: Double = TARGET_DB,
        maxGainDb: Double = MAX_GAIN_DB,
    ): Result {
        val gainDb = (targetDb - speechLevelDb(audio)).coerceIn(0.0, maxGainDb)
        val factor = (10.0.pow(gainDb / 20)).toFloat()
        val out = FloatArray(audio.size) { softLimit(audio[it] / 32768f * factor) }
        return Result(out, gainDb)
    }

    /** RMS level of the loud frames, in dBFS. Silence gives [AudioFeatures.SILENCE_DB]. */
    fun speechLevelDb(audio: ShortArray): Double {
        val frames = AudioFeatures.analyze(audio, sampleRate = 16_000, withVoicing = false).map { it.db }
        if (frames.isEmpty()) return AudioFeatures.dbfs(audio)
        val loudest = frames.max()
        if (loudest <= AudioFeatures.SILENCE_DB) return AudioFeatures.SILENCE_DB
        val loud = frames.filter { it >= loudest - SPEECH_RANGE_DB }
        val meanPower = loud.sumOf { 10.0.pow(it / 10) } / loud.size
        return 10 * log10(meanPower)
    }

    /** Linear below [KNEE]; above it, tanh bends the curve so |output| stays below 1. */
    internal fun softLimit(x: Float): Float {
        val a = abs(x)
        if (a <= KNEE) return x
        return sign(x) * (KNEE + (1 - KNEE) * tanh((a - KNEE) / (1 - KNEE)))
    }
}
