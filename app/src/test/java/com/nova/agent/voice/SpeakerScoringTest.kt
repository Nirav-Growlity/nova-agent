package com.nova.agent.voice

import com.nova.agent.voice.speaker.SpeakerScoring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerScoringTest {

    private fun audio(n: Int) = ShortArray(n) { it.toShort() }

    @Test
    fun windowsOverlapAndTheLastOneEndsAtTheEnd() {
        val w = SpeakerScoring.windows(audio(10), window = 4, hop = 2)
        assertEquals(listOf(0, 2, 4, 6), w.map { it.first().toInt() })
        assertEquals(9, w.last().last().toInt())
    }

    @Test
    fun unevenLengthAddsAFinalWindowAlignedToTheEnd() {
        val w = SpeakerScoring.windows(audio(11), window = 4, hop = 4)
        assertEquals(listOf(0, 4, 7), w.map { it.first().toInt() })
    }

    @Test
    fun audioShorterThanAWindowGivesNoWindows() {
        assertTrue(SpeakerScoring.windows(audio(3), window = 4, hop = 2).isEmpty())
        assertNull(SpeakerScoring.trailingWindow(audio(3), window = 4))
    }

    @Test
    fun trailingWindowIsTheEndOfTheAudio() {
        val w = SpeakerScoring.trailingWindow(audio(10), window = 3)!!
        assertEquals(listOf(7, 8, 9), w.map { it.toInt() })
    }

    @Test
    fun bestProfileIsChosenByMeanAndUnvoicedWindowsAreSkipped() {
        val s = SpeakerScoring.summarize(
            listOf(floatArrayOf(0.2f, 0.9f), null, floatArrayOf(0.3f, 0.7f), floatArrayOf(0.1f, 0.8f))
        )!!
        assertEquals(1, s.bestProfile)
        assertEquals(0.8f, s.mean, 1e-4f)
        assertEquals(0.7f, s.low, 1e-4f)
        assertEquals(3, s.voicedWindows)
    }

    @Test
    fun noVoicedWindowsMeansNoSummary() {
        assertNull(SpeakerScoring.summarize(listOf(null, null)))
        assertNull(SpeakerScoring.summarize(emptyList()))
    }

    @Test
    fun ownerStartsSentenceImpostorFinishes_policyConfidenceFollowsTheWeakPart() {
        // Mean stays above the reject line (owner isn't dropped), but the confidence ActionPolicy
        // sees is the impostor's part, so SENSITIVE actions are blocked.
        val s = SpeakerScoring.summarize(listOf(floatArrayOf(0.9f), floatArrayOf(0.9f), floatArrayOf(0.2f)))
        val check = SpeakerScoring.decide(s, rejectBelow = 0.3f, whisper = false, engine = "t")
        assertTrue(check.accepted)
        assertEquals(0.2f, check.confidence, 1e-4f)
    }

    @Test
    fun lowMeanRejects() {
        val s = SpeakerScoring.summarize(listOf(floatArrayOf(0.1f), floatArrayOf(0.2f)))
        val check = SpeakerScoring.decide(s, rejectBelow = 0.3f, whisper = false, engine = "t")
        assertFalse(check.accepted)
        assertNotNull(check.score)
    }

    @Test
    fun notEnoughVoiceIsUnverifiedNotRejected() {
        val check = SpeakerScoring.decide(null, rejectBelow = 0.3f, whisper = false, engine = "t")
        assertTrue(check.accepted)
        assertFalse(check.scored)
        assertEquals(0f, check.confidence, 0f)
    }

    @Test
    fun whisperFlagIsCarried() {
        val s = SpeakerScoring.summarize(listOf(floatArrayOf(0.9f)))
        assertTrue(SpeakerScoring.decide(s, 0.3f, whisper = true, engine = "t").whisperProfile)
    }

    @Test
    fun aRejectedVoiceIsNeverAWhisperMatch() {
        // A stranger scores a little higher on the whispered print than on the normal one.
        val s = SpeakerScoring.summarize(listOf(floatArrayOf(0.05f, 0.12f)))
        val check = SpeakerScoring.decide(s, 0.3f, whisper = true, engine = "t")
        assertFalse(check.accepted)
        assertFalse(check.whisperProfile)
    }

    @Test
    fun lowQuantileIsTheMinimumForFewWindows() {
        assertEquals(0.1f, SpeakerScoring.lowQuantile(listOf(0.5f, 0.1f, 0.9f), 0.2f), 0f)
        // Ten windows: the 2nd lowest (nearest rank of 20 %).
        val ten = (1..10).map { it / 10f }
        assertEquals(0.2f, SpeakerScoring.lowQuantile(ten, 0.2f), 1e-4f)
    }
}
