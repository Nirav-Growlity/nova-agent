package com.nova.agent.voice.speaker

/**
 * The result of checking one piece of audio against the owner's voiceprints.
 *
 * [confidence] is what ActionPolicy sees. [score] is the 0–1 voice score when there was enough
 * speech to judge, else null. Unscored checks never reject (no evidence of another voice), but an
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
    /** Nobody checked: voice check is off or has no voiceprints, so "owner" is only a default. */
    val assumed: Boolean = false,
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

    /**
     * Voiceprints are mostly enrolled in a normal voice, so the check often rejects the owner's
     * own whisper. Dropping it silently would make whisper mode useless; instead a rejected whisper
     * is let through with confidence 0, which ActionPolicy limits to SAFE actions. It keeps its
     * score, so as a later check it still pulls the conversation's trust down to 0 (an unscored
     * check would be ignored and let a stranger's whisper inherit the owner's trust).
     */
    fun forWhisper(): SpeakerCheck =
        if (accepted) this else copy(accepted = true, confidence = 0f, engine = "$engine; whisper not matched")

    companion object {
        /** A trusted trigger: typed text, or push-to-talk on an unlocked phone. */
        fun owner(engine: String) = SpeakerCheck(confidence = 1f, accepted = true, engine = engine)

        /** Voice check not set up: everyone is treated as the owner, but nothing proved it. */
        fun assumedOwner(engine: String) = SpeakerCheck(confidence = 1f, accepted = true, engine = engine, assumed = true)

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

/** Speaker verification seam: on-device voice embeddings ([VoiceprintVerifier]). */
interface SpeakerVerifier {
    /** True when the owner has enrolled voiceprints and voice check is switched on. */
    val isActive: Boolean

    /** Loads whatever a check needs, so the first wake word doesn't wait for it. */
    suspend fun warmUp() = Unit

    suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck
}

/** No verification (M1 behaviour, and for tests): everyone is the owner. */
class PassThroughSpeakerVerifier : SpeakerVerifier {
    override val isActive = false
    override suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment) =
        SpeakerCheck.assumedOwner("pass-through")
}
