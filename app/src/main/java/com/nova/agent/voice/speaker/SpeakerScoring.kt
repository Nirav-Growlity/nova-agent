package com.nova.agent.voice.speaker

import kotlin.math.ceil

/**
 * The maths between per-window voice scores and a [SpeakerCheck]. Pure Kotlin, so it is
 * unit-tested without the model.
 *
 * Two numbers come out of an utterance, on purpose:
 *  - the **mean** score of the best voiceprint decides a silent reject, so one bad window
 *    (a cough, a car horn) doesn't drop the owner;
 *  - a **low quantile** across windows becomes the policy confidence, so "owner starts the
 *    sentence, someone else finishes it" can't borrow the owner's score.
 */
object SpeakerScoring {

    data class Summary(
        /** Index into the profile list passed to the scorer. */
        val bestProfile: Int,
        val mean: Float,
        val low: Float,
        val voicedWindows: Int,
    )

    /** Overlapping windows of [window] samples, [hop] apart, the last one ending at the end. */
    fun windows(audio: ShortArray, window: Int, hop: Int): List<ShortArray> {
        require(window > 0 && hop > 0)
        if (audio.size < window) return emptyList()
        val starts = generateSequence(0) { it + hop }.takeWhile { it + window <= audio.size }.toMutableList()
        val lastStart = audio.size - window
        if (starts.last() != lastStart) starts += lastStart
        return starts.map { audio.copyOfRange(it, it + window) }
    }

    /** The single window ending at the end of [audio] (wake-word detection point). */
    fun trailingWindow(audio: ShortArray, window: Int): ShortArray? =
        if (audio.size < window) null else audio.copyOfRange(audio.size - window, audio.size)

    /**
     * [perWindow] holds the scores for each window (one value per profile), or null where
     * there was too little speech. Returns null when no window had enough voice.
     */
    fun summarize(perWindow: List<FloatArray?>): Summary? {
        val voiced = perWindow.filterNotNull().filter { it.isNotEmpty() }
        if (voiced.isEmpty()) return null
        val profiles = voiced.minOf { it.size }
        val means = FloatArray(profiles) { p -> voiced.map { it[p] }.average().toFloat() }
        val best = means.indices.maxBy { means[it] }
        return Summary(
            bestProfile = best,
            mean = means[best],
            low = lowQuantile(voiced.map { it[best] }, LOW_QUANTILE),
            voicedWindows = voiced.size,
        )
    }

    /** Nearest-rank quantile; for five windows or fewer this is the minimum. */
    fun lowQuantile(values: List<Float>, q: Float): Float {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val rank = ceil(q * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /**
     * Turns a summary into the pipeline's decision. [whisper] = the best profile is a whispered one.
     * That only means something for a match: for a stranger the "best" of several low scores is
     * chance, and calling it a whisper would turn the rejection into "unverified".
     */
    fun decide(summary: Summary?, rejectBelow: Float, whisper: Boolean, engine: String): SpeakerCheck = when {
        summary == null -> SpeakerCheck.unverified("$engine: not enough voice to check")
        summary.mean < rejectBelow -> SpeakerCheck(
            confidence = summary.mean, accepted = false, engine = engine, score = summary.mean, whisperProfile = false,
        )
        else -> SpeakerCheck(
            confidence = summary.low, accepted = true, engine = engine, score = summary.mean, whisperProfile = whisper,
        )
    }

    const val LOW_QUANTILE = 0.2f
}
