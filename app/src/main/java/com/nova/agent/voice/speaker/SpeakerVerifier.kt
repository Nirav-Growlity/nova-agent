package com.nova.agent.voice.speaker

data class SpeakerCheck(
    /** 0..1, how sure we are this is the enrolled owner. Fed into ActionPolicy. */
    val confidence: Float,
    /** False means "not the owner": the pipeline drops the request silently. */
    val accepted: Boolean,
    val engine: String,
)

/** Speaker verification seam. M2 plugs Picovoice Eagle in here. */
interface SpeakerVerifier {
    suspend fun verify(audio: ShortArray, sampleRate: Int, whisper: Boolean = false): SpeakerCheck
}

/** Milestone 1: everyone is the owner. */
class PassThroughSpeakerVerifier : SpeakerVerifier {
    override suspend fun verify(audio: ShortArray, sampleRate: Int, whisper: Boolean) =
        SpeakerCheck(confidence = 1f, accepted = true, engine = "pass-through")
}
