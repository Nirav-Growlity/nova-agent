package com.nova.agent.voice.speaker

import kotlin.math.sqrt

/**
 * Turns speech into a voice embedding: a unit-length vector that points in nearly the same
 * direction for the same voice. The seam that lets scoring and enrollment run in unit tests.
 */
interface VoiceEmbedder {
    /** Voiceprints only compare within one model, so each stores the id of the one that made it. */
    val modelId: String

    /** Null when the audio is too short for the model. */
    fun embed(audio: ShortArray): FloatArray?
}

internal object Vectors {
    /** Scales to unit length, or null for a zero or broken (NaN, infinite) vector. */
    fun normalized(v: FloatArray): FloatArray? {
        var sum = 0.0
        for (x in v) sum += x * x.toDouble()
        if (!sum.isFinite() || sum <= 1e-12) return null
        val scale = 1.0 / sqrt(sum)
        return FloatArray(v.size) { (v[it] * scale).toFloat() }
    }

    /** Cosine of two unit vectors; NaN if they can't be compared, which the scoring treats as "no score". */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return Float.NaN
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    fun mean(vectors: List<FloatArray>): FloatArray? {
        val out = FloatArray(vectors.firstOrNull()?.size ?: return null)
        for (v in vectors) for (i in out.indices) out[i] += v[i]
        return normalized(out)
    }
}
