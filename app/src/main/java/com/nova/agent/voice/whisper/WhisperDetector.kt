package com.nova.agent.voice.whisper

/** What [WhisperDetector] measured. Logged to the Debug tab so the thresholds can be tuned. */
data class WhisperVerdict(
    val isWhisper: Boolean,
    /** Share of speech frames that have a pitch. Normal speech ≈ 0.5–0.9, whispers ≈ 0–0.2. */
    val voicedRatio: Double,
    /** Median level of the speech frames, dBFS. */
    val speechDb: Double,
    /** Estimated background level, dBFS. */
    val floorDb: Double,
    val speechFrames: Int,
) {
    fun describe(): String =
        "voiced %.2f, speech %.1f dBFS, floor %.1f dBFS, %d speech frames".format(voicedRatio, speechDb, floorDb, speechFrames)
}

/**
 * Whisper = speech that is there (clearly above the background) but has no pitch, and is quiet.
 *
 * 1. The background level is a low percentile of the frame levels, so it works without a
 *    separate calibration step as long as the clip has some pause in it.
 * 2. Speech frames are those well above that background (and above an absolute minimum, so a
 *    silent room doesn't turn mic hiss into "speech").
 * 3. Among speech frames, count how many are voiced. Normal speech is mostly vowels, which are
 *    voiced; a whisper has none.
 *
 * Thresholds are starting points for the OnePlus Nord mic and typical earbuds; check the
 * WHISPER events on the Debug tab and adjust [Params] if real whispers are missed.
 */
class WhisperDetector(private val params: Params = Params()) {

    data class Params(
        val speechAboveFloorDb: Double = 8.0,
        val minSpeechDb: Double = -65.0,
        val voicedAt: Double = 0.5,
        val maxVoicedRatio: Double = 0.25,
        /** Shouting into the mic without voice (rare) isn't a whisper; keeps loud noise out. */
        val maxWhisperDb: Double = -22.0,
        val minSpeechFrames: Int = 8,
        val floorQuantile: Double = 0.1,
    )

    fun classify(audio: ShortArray, sampleRate: Int = 16_000): WhisperVerdict {
        val frames = AudioFeatures.analyze(audio, sampleRate)
        if (frames.isEmpty()) return WhisperVerdict(false, 0.0, AudioFeatures.SILENCE_DB, AudioFeatures.SILENCE_DB, 0)

        val floor = AudioFeatures.quantile(frames.map { it.db }, params.floorQuantile)
        val speech = frames.filter { it.db > floor + params.speechAboveFloorDb && it.db > params.minSpeechDb }
        if (speech.isEmpty()) return WhisperVerdict(false, 0.0, AudioFeatures.SILENCE_DB, floor, 0)

        val voicedRatio = speech.count { it.voicing >= params.voicedAt }.toDouble() / speech.size
        val speechDb = AudioFeatures.quantile(speech.map { it.db }, 0.5)
        val whisper = speech.size >= params.minSpeechFrames &&
            voicedRatio < params.maxVoicedRatio &&
            speechDb < params.maxWhisperDb
        return WhisperVerdict(whisper, voicedRatio, speechDb, floor, speech.size)
    }
}
