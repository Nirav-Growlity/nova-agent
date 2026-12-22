package com.nova.agent.voice.speaker

import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.AudioMode
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.pipeline.NovaPipeline
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * What the Voice screen talks to: enroll, test and delete voiceprints. Each recording pauses
 * the wake word through the pipeline, so nothing else uses the mic at the same time.
 */
class VoiceCheck(
    private val store: VoiceProfileStore,
    private val enrollment: VoiceEnrollment,
    private val voiceMic: VoiceMic,
    private val verifier: VoiceprintVerifier,
    private val pipeline: NovaPipeline,
    private val audioModes: AudioModeManager,
    private val focus: AudioFocusController,
) {
    val enrolled: StateFlow<Set<VoiceProfileKind>> = store.enrolled

    suspend fun enroll(kind: VoiceProfileKind, onProgress: (VoiceEnrollment.Progress) -> Unit): VoiceEnrollment.Outcome =
        pipeline.withMicPaused { enrollment.run(kind, onProgress) } ?: BUSY

    suspend fun delete(kind: VoiceProfileKind) = store.delete(kind)

    /** Unreadable, or made by Eagle or another model version: the screen offers to re-enroll. */
    suspend fun needsReenroll(kinds: Set<VoiceProfileKind>): Set<VoiceProfileKind> =
        kinds.filter { verifier.needsReenroll(it) }.toSet()

    /** The mic Nova would use right now: earphones in Earphone mode when a headset mic exists. */
    fun currentMic(): MicKind {
        val route = audioModes.state.value
        return if (route.mode == AudioMode.EARPHONE && route.headsetMic != null) MicKind.HEADSET else MicKind.PHONE
    }

    sealed class TestOutcome {
        data class Done(val mic: MicKind, val perProfile: Map<VoiceProfileKind, Float?>, val check: SpeakerCheck) : TestOutcome()
        data class Failed(val message: String) : TestOutcome()
    }

    /** Records a few seconds and shows how they score against each voiceprint for that mic. */
    suspend fun test(mic: MicKind = currentMic()): TestOutcome = pipeline.withMicPaused {
        val buffer = UtteranceBuffer(TEST_MS.toInt() * SAMPLE_RATE / 1000)
        var opened: VoiceMic.Opened? = null
        focus.duck()
        try {
            opened = voiceMic.open(mic, SAMPLE_RATE, FRAME) { buffer.append(it) }
            when (opened) {
                is VoiceMic.Opened.Failed -> return@withMicPaused TestOutcome.Failed(opened.message)
                is VoiceMic.Opened.Ok -> delay(TEST_MS)
            }
        } finally {
            (opened as? VoiceMic.Opened.Ok)?.capture?.stop()
            focus.release()
        }
        val audio = buffer.toArray()
        val (check, scores) = verifier.inspect(audio, mic)
            ?: return@withMicPaused TestOutcome.Failed("Couldn't score that. Re-enroll your ${mic.label} voiceprints, then try again.")
        TestOutcome.Done(mic, scores, check)
    } ?: TestOutcome.Failed(BUSY.message)

    private companion object {
        val BUSY = VoiceEnrollment.Outcome.Failed("Nova is busy with a request. Try again in a moment.")
        const val SAMPLE_RATE = 16_000
        const val FRAME = 512
        const val TEST_MS = 4_000L
    }
}
