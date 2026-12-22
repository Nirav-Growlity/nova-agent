package com.nova.agent.voice

import com.nova.agent.pipeline.SpeakerTrust
import com.nova.agent.voice.speaker.SpeakerCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTrustTest {
    private fun scored(score: Float, confidence: Float = score, accepted: Boolean = true, whisper: Boolean = false) =
        SpeakerCheck(confidence, accepted, "voice check", score, whisper)

    private val unscored = SpeakerCheck.unverified("short")

    // ---- SpeakerCheck.refinedBy

    @Test
    fun unscoredLaterCheckChangesNothing() {
        val wake = scored(0.9f)
        assertSame(wake, wake.refinedBy(unscored))
        assertSame(wake, wake.refinedBy(null))
    }

    @Test
    fun laterRejectionWins() {
        assertFalse(scored(0.9f).refinedBy(scored(0.1f, accepted = false)).accepted)
    }

    @Test
    fun twoScoredChecksKeepTheLowerConfidence() {
        val r = scored(0.9f).refinedBy(scored(0.6f))
        assertEquals(0.6f, r.confidence, 0f)
        assertEquals(0.6f, r.score!!, 0f)
    }

    @Test
    fun unscoredWakeTakesTheCommandScore() {
        val r = unscored.refinedBy(scored(0.8f))
        assertEquals(0.8f, r.confidence, 0f)
    }

    @Test
    fun unlockedPushToTalkIsLoweredByAWeakCommandScore() {
        val r = SpeakerCheck.owner("push-to-talk, phone unlocked").refinedBy(scored(0.4f))
        assertEquals(0.4f, r.confidence, 0f)
    }

    @Test
    fun whisperFlagIsSticky() {
        assertTrue(scored(0.9f, whisper = true).refinedBy(scored(0.9f)).whisperProfile)
    }

    // ---- SpeakerTrust

    @Test
    fun trustOnlyGoesDown() {
        val t = SpeakerTrust(scored(0.6f))
        assertTrue(t.refine(scored(0.95f)))
        assertEquals(0.6f, t.current.confidence, 0f)
        assertTrue(t.refine(scored(0.5f)))
        assertEquals(0.5f, t.current.confidence, 0f)
    }

    @Test
    fun rejectedFollowUpIsReportedAndLeavesTrustUnchanged() {
        val t = SpeakerTrust(scored(0.8f))
        assertFalse(t.refine(scored(0.1f, accepted = false)))
        assertEquals(0.8f, t.current.confidence, 0f)
    }

    @Test
    fun spokenYesMustMeetThePolicyBarWhenScored() {
        val t = SpeakerTrust(scored(0.9f))
        assertFalse(t.acceptsSpokenYes(scored(0.4f)))
        assertTrue(t.acceptsSpokenYes(scored(0.6f)))
        assertFalse(t.acceptsSpokenYes(scored(0.9f, accepted = false)))
    }

    @Test
    fun whisperedYesNeedsTheHigherBar() {
        val t = SpeakerTrust(scored(0.9f))
        assertFalse(t.acceptsSpokenYes(scored(0.7f, whisper = true)))
        assertTrue(t.acceptsSpokenYes(scored(0.85f, whisper = true)))
    }

    @Test
    fun unscoredYesFallsBackToConversationTrust() {
        assertTrue(SpeakerTrust(scored(0.9f)).acceptsSpokenYes(unscored))
        assertTrue(SpeakerTrust(scored(0.9f)).acceptsSpokenYes(null))
    }
}
