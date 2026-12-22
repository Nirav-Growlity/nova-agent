package com.nova.agent

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import com.nova.agent.pipeline.ListenRoute
import com.nova.agent.pipeline.SpeakerTrust
import com.nova.agent.pipeline.WhisperRouting
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.policy.PolicyDecision
import com.nova.agent.voice.speaker.SpeakerCheck
import com.nova.agent.voice.whisper.WhisperSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperRoutingTest {

    private fun route(channel: InputChannel, whispered: Boolean = false, state: Boolean = false, ready: Boolean = true, on: Boolean = true) =
        WhisperRouting.route(channel, whispered, state, ready, on)

    // ---- which listen path

    @Test
    fun mediaButtonAlwaysRecordsFirst() {
        assertEquals(ListenRoute.RECORD_FIRST, route(InputChannel.VOICE_MEDIA_BUTTON))
    }

    @Test
    fun wakeWordFollowsItsOwnPhrase() {
        assertEquals(ListenRoute.RECORD_FIRST, route(InputChannel.VOICE_WAKE_WORD, whispered = true))
        // A normal-voice "Hey Nova" during whisper state means the user is talking normally again.
        assertEquals(ListenRoute.RECOGNIZER, route(InputChannel.VOICE_WAKE_WORD, state = true))
    }

    @Test
    fun followUpsAndPushToTalkFollowWhisperState() {
        assertEquals(ListenRoute.RECORD_FIRST, route(InputChannel.VOICE_FOLLOW_UP, whispered = true))
        assertEquals(ListenRoute.RECORD_FIRST, route(InputChannel.VOICE_PUSH_TO_TALK, state = true))
        assertEquals(ListenRoute.RECOGNIZER, route(InputChannel.VOICE_PUSH_TO_TALK))
    }

    @Test
    fun assistantGestureIsNotASilentTrigger() {
        // Unlike the earbud button it doesn't always record first; it follows whisper state like push-to-talk.
        assertEquals(ListenRoute.RECOGNIZER, route(InputChannel.VOICE_ASSISTANT))
        assertEquals(ListenRoute.RECORD_FIRST, route(InputChannel.VOICE_ASSISTANT, state = true))
    }

    @Test
    fun needsTheModelAndDetection() {
        assertEquals(ListenRoute.RECOGNIZER, route(InputChannel.VOICE_MEDIA_BUTTON, ready = false))
        assertEquals(ListenRoute.RECOGNIZER, route(InputChannel.VOICE_FOLLOW_UP, whispered = true, on = false))
    }

    // ---- quiet replies

    @Test
    fun whisperedRepliesAreQuietOrText() {
        assertEquals(WhisperRouting.WHISPER_TTS_VOLUME, WhisperRouting.replyVolume(AudioMode.EARPHONE, true, 0.6f))
        assertNull(WhisperRouting.replyVolume(AudioMode.PHONE, true, 0.6f))
        assertEquals(1f, WhisperRouting.replyVolume(AudioMode.EARPHONE, false, 0.6f))
        assertEquals(0.6f, WhisperRouting.replyVolume(AudioMode.PHONE, false, 0.6f))
    }

    // ---- whisper state

    @Test
    fun whisperStateRaisesSensitivityForThreeMinutes() {
        val session = WhisperSession()
        assertEquals(0.5f, session.sensitivity(0.5f, now = 0), 0f)
        session.start(now = 1_000)
        assertEquals(0.7f, session.sensitivity(0.5f, now = 2_000), 1e-6f)
        assertEquals(0.9f, session.sensitivity(0.8f, now = 2_000), 1e-6f) // capped
        assertEquals(0.95f, session.sensitivity(0.95f, now = 2_000), 0f) // never lowered
        assertEquals(1_000L, session.remainingMs(now = 1_000 + WhisperSession.DURATION_MS - 1_000))
        assertFalse(session.isActive(now = 1_000 + WhisperSession.DURATION_MS))
        session.start(now = 0); session.end()
        assertFalse(session.isActive(now = 1))
    }

    // ---- trust: low-confidence whispers are SAFE only

    private val policy = ActionPolicy()
    private val sensitive = ActionRequest("open_app", ActionTier.SENSITIVE, "open WhatsApp")

    private fun decide(trust: SpeakerTrust) = policy.evaluate(
        sensitive,
        PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.EARPHONE, deviceLocked = false, speakerConfidence = trust.current.confidence, whisper = true),
    )

    @Test
    fun rejectedWhisperIsKeptButUnverified() {
        val rejected = SpeakerCheck(0.1f, accepted = false, engine = "voice check", score = 0.1f)
        val kept = rejected.forWhisper()
        assertTrue(kept.accepted)
        assertEquals(0f, kept.confidence, 0f)
        assertTrue(kept.scored)
        val accepted = SpeakerCheck(0.9f, accepted = true, engine = "voice check", score = 0.9f)
        assertSame(accepted, accepted.forWhisper())
    }

    @Test
    fun strangersWhisperedFollowUpDoesNotInheritOwnersTrust() {
        val trust = SpeakerTrust(SpeakerCheck(0.9f, accepted = true, engine = "voice check", score = 0.9f))
        val stranger = SpeakerCheck(0.05f, accepted = false, engine = "voice check", score = 0.05f).forWhisper()
        assertTrue(trust.refine(stranger))
        assertEquals(0f, trust.current.confidence, 0f)
        assertTrue(decide(trust) is PolicyDecision.Deny)
    }

    @Test
    fun whisperWithoutVoiceprintIsSafeOnly() {
        val trust = SpeakerTrust(SpeakerCheck.assumedOwner("voice check: not enrolled"))
        trust.markWhisper()
        assertEquals(0f, trust.current.confidence, 0f)
        assertTrue(decide(trust) is PolicyDecision.Deny)
    }

    @Test
    fun verifiedWhisperMayDoMore() {
        val trust = SpeakerTrust(SpeakerCheck(0.9f, accepted = true, engine = "voice check", score = 0.9f, whisperProfile = true))
        trust.markWhisper()
        assertEquals(0.9f, trust.current.confidence, 0f)
        assertTrue(decide(trust) is PolicyDecision.Confirm)
    }

    @Test
    fun weaklyMatchedWhisperIsSafeOnly() {
        val trust = SpeakerTrust(SpeakerCheck(0.6f, accepted = true, engine = "voice check", score = 0.6f))
        trust.markWhisper()
        assertTrue(decide(trust) is PolicyDecision.Deny) // fine for normal voice (≥0.5), not for a whisper (<0.8)
    }

    @Test
    fun unlockedPushToTalkIsAlreadyTrusted() {
        val trust = SpeakerTrust(SpeakerCheck.owner("push-to-talk, phone unlocked"))
        trust.markWhisper()
        assertEquals(1f, trust.current.confidence, 0f)
    }
}
