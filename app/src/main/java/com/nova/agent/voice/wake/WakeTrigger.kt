package com.nova.agent.voice.wake

/** The score "Hey Nova" has to reach for a sensitivity from Settings (0–1, higher = easier to wake). */
object WakeThreshold {
    /**
     * 0.5 (the default) is 0.8: no false wake in 16 hours of recorded speech, music and noise. The
     * upper half of the slider reaches further down, because that is where whispers and noisy rooms
     * need help. The README's wake word table shows what each threshold means.
     */
    fun of(sensitivity: Float): Float {
        val s = sensitivity.coerceIn(0f, 1f)
        return if (s <= 0.5f) LEAST + (DEFAULT - LEAST) * s * 2 else DEFAULT + (MOST - DEFAULT) * (s - 0.5f) * 2
    }

    private const val LEAST = 0.97f
    private const val DEFAULT = 0.8f
    private const val MOST = 0.4f
}

/** Fires when two neighbouring scores (80 ms apart) average at least [threshold], so one stray score rarely can. */
class WakeTrigger(private val threshold: Float) {
    private var previous = 0f

    /** The average behind the last [offer]. */
    var level = 0f
        private set

    fun offer(score: Float): Boolean {
        level = (score + previous) / 2
        previous = score
        return level >= threshold
    }

    fun reset() {
        previous = 0f
        level = 0f
    }
}
