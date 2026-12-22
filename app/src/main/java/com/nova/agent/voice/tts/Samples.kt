package com.nova.agent.voice.tts

/** Pure helpers for the voice's raw audio (unit-tested). */
object Samples {
    /** Quieter than this (≈ -46 dBFS) at the edges is silence. */
    private const val SILENCE = 0.005f

    /**
     * Cuts the silence around the speech, keeping [keepMs] of it so soft sounds aren't clipped.
     * Supertonic starts every piece with 0.3–0.6 s of nothing, which the user would wait through.
     */
    fun trimSilence(samples: FloatArray, sampleRate: Int, keepMs: Int = 40): FloatArray {
        val first = samples.indexOfFirst { it > SILENCE || it < -SILENCE }
        if (first < 0) return samples
        val last = samples.indexOfLast { it > SILENCE || it < -SILENCE }
        val keep = sampleRate * keepMs / 1000
        return samples.copyOfRange((first - keep).coerceAtLeast(0), (last + 1 + keep).coerceAtMost(samples.size))
    }
}
