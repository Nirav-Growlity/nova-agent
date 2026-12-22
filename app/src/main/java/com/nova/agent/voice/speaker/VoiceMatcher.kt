package com.nova.agent.voice.speaker

/**
 * Scores audio against voiceprints: windows of speech → embedding → cosine → 0–1 score. Pure, so
 * every "can't really tell" case is unit-tested to end as a failure or a missing score.
 */
object VoiceMatcher {
    sealed class Scored {
        /** [perWindow]: one score per print, or null where the window had too little speech. */
        data class Done(val kinds: List<VoiceProfileKind>, val perWindow: List<FloatArray?>) : Scored()
        data class Failed(val reason: String) : Scored()
    }

    fun score(
        audio: ShortArray,
        segment: SpeechSegment,
        prints: List<VoiceProfileStore.Loaded.Ok>,
        embedder: VoiceEmbedder,
    ): Scored {
        val usable = prints.filter { VoiceprintFormat.compatible(it.print, embedder.modelId) }
        if (usable.isEmpty()) return Scored.Failed("voiceprints are from an older version; re-enroll")
        val profiles = usable.map { Vectors.normalized(it.print.vector) ?: return Scored.Failed("damaged voiceprint; re-enroll") }
        val perWindow = windows(audio, segment).map { window ->
            val speech = SpeechTrim.speechOnly(window)
            if (speech.size < MIN_SPEECH_SAMPLES) return@map null
            val voice = embedder.embed(speech) ?: return@map null
            FloatArray(profiles.size) { p ->
                val cosine = Vectors.cosine(profiles[p], voice)
                if (cosine.isNaN()) return Scored.Failed("voiceprint doesn't fit the model; re-enroll")
                VoiceCalibration.score(cosine)
            }
        }
        return Scored.Done(usable.map { it.kind }, perWindow)
    }

    /** A clip shorter than a window is judged whole; [MIN_SPEECH_SAMPLES] still applies to it. */
    private fun windows(audio: ShortArray, segment: SpeechSegment): List<ShortArray> = when (segment) {
        SpeechSegment.WAKE_WORD -> listOf(SpeakerScoring.trailingWindow(audio, WAKE_WINDOW) ?: audio)
        SpeechSegment.UTTERANCE -> SpeakerScoring.windows(audio, UTTERANCE_WINDOW, UTTERANCE_WINDOW / 2).ifEmpty { listOf(audio) }
    }

    /** 1.5 s: the wake phrase plus the detector's delay. */
    const val WAKE_WINDOW = 24_000
    const val UTTERANCE_WINDOW = 32_000
    /** 0.5 s of actual speech. A "Hey Nova" has about 0.6 s. */
    const val MIN_SPEECH_SAMPLES = 8_000
}
