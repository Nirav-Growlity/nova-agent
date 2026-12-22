package com.nova.agent.voice.whisper

/**
 * "Whisper state": the few minutes after the user whispered to Nova. While it lasts, the wake
 * word is more sensitive (a whispered "Hey Nova" is weak), follow-ups and push-to-talk record first
 * and go to Whisper, and replies stay quiet. Times are passed in so it's testable.
 */
class WhisperSession(
    private val durationMs: Long = DURATION_MS,
    private val boost: Float = SENSITIVITY_BOOST,
    private val cap: Float = MAX_SENSITIVITY,
) {
    @Volatile private var until = 0L

    fun start(now: Long) { until = now + durationMs }

    fun end() { until = 0L }

    fun isActive(now: Long): Boolean = now < until

    fun remainingMs(now: Long): Long = (until - now).coerceAtLeast(0L)

    /** Wake word sensitivity to use now. Never lowers a setting the user already put above the cap. */
    fun sensitivity(base: Float, now: Long): Float =
        if (isActive(now)) maxOf(base, minOf(cap, base + boost)) else base

    companion object {
        const val DURATION_MS = 3 * 60_000L
        const val SENSITIVITY_BOOST = 0.2f
        /** Above this ordinary speech sets the wake word off too often. */
        const val MAX_SENSITIVITY = 0.9f
    }
}
