package com.nova.agent.voice.speaker

/**
 * Turns the speaker model's cosine similarity into the 0–1 score the rest of Nova uses, so the
 * lines drawn there keep their meaning: 0.3 = someone else, 0.5 = sure enough for calls and texts,
 * 0.8 = sure enough for a whispered one.
 *
 * The anchors come from 67 test voices (README, "Voice check"). Different people land around 0.1
 * and rarely above 0.4; the same person lands around 0.45–0.6 on a bare "Hey Nova", 0.6–0.7 on a
 * sentence.
 */
object VoiceCalibration {
    private val COSINES = floatArrayOf(0f, 0.30f, 0.40f, 0.52f, 0.75f)
    private val SCORES = floatArrayOf(0f, 0.30f, 0.50f, 0.80f, 1f)

    fun score(cosine: Float): Float {
        if (cosine.isNaN() || cosine <= 0f) return 0f
        if (cosine >= COSINES.last()) return 1f
        val i = COSINES.indexOfFirst { cosine < it }
        val share = (cosine - COSINES[i - 1]) / (COSINES[i] - COSINES[i - 1])
        return SCORES[i - 1] + share * (SCORES[i] - SCORES[i - 1])
    }
}
