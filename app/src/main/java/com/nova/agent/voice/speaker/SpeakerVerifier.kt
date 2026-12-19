package com.nova.agent.voice.speaker

/**
 * The result of checking one piece of audio against the owner's voiceprints.
 *
 * [confidence] is what ActionPolicy sees. [score] is the raw Eagle score when Eagle heard enough
 * voice to judge, else null. Unscored checks never reject (no evidence of another voice), but an
 * active voice check gives them confidence 0, so they are limited to SAFE actions.
 */
data class SpeakerCheck(
    val confidence: Float,
    /** False means "someone else": the pipeline drops the request silently. */
    val accepted: Boolean,
    val engine: String,
    val score: Float? = null,
    /** The best match was a whispered voiceprint. ActionPolicy treats that as a whisper (stricter). */
    val whisperProfile: Boolean = false,
) {
    val scored: Boolean get() = score != null

    /**
     * Combines this check with a later one for the same request (wake word → command → follow-up).
     * An unscored check is no evidence either way: as the later check it changes nothing, and as
     * the earlier one it gives way to a real score. Once there is a score, trust can only go down:
     * a rejection wins and two scores keep the lower confidence.
     */
    fun refinedBy(next: SpeakerCheck?): SpeakerCheck = when {
        next == null || !next.scored -> this
        !next.accepted -> next
        !scored -> next
        else -> SpeakerCheck(
            confidence = minOf(confidence, next.confidence),
            accepted = accepted,
            engine = next.engine,
            score = minOf(score!!, next.score!!),
            whisperProfile = whisperProfile || next.whisperProfile,
        )
    }

    companion object {
        /** Voice check not set up, or a trusted trigger (typed text, unlocked push-to-talk). */
        fun owner(engine: String) = SpeakerCheck(confidence = 1f, accepted = true, engine = engine)

        /** Voice check is on but this audio couldn't be checked: allowed, SAFE actions only. */
        fun unverified(engine: String) = SpeakerCheck(confidence = 0f, accepted = true, engine = engine)
    }
}

/** What the audio is. It decides which part of it gets scored. */
enum class SpeechSegment {
    /** Pre-roll ending at wake-word detection: only the trailing window (the phrase itself) counts. */
    WAKE_WORD,
    /** A command, follow-up or answer: overlapping windows across the whole utterance. */
    UTTERANCE,
}

/** Speaker verification seam: Picovoice Eagle since M2. */
interface SpeakerVerifier {
    /** True when the owner has enrolled voiceprints and voice check is switched on. */
    val isActive: Boolean

    suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck
}

/** No verification (M1 behaviour, and for tests): everyone is the owner. */
class PassThroughSpeakerVerifier : SpeakerVerifier {
    override val isActive = false
    override suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment) =
        SpeakerCheck.owner("pass-through")
}
