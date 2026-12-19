package com.nova.agent.voice.whisper

import com.nova.agent.voice.whisper.Signals.concat
import com.nova.agent.voice.whisper.Signals.silence
import com.nova.agent.voice.whisper.Signals.voiced
import com.nova.agent.voice.whisper.Signals.whisper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperDetectorTest {
    private val detector = WhisperDetector()

    private fun utterance(speech: ShortArray) = concat(silence(0.5), speech, silence(0.5))

    @Test
    fun levelOfKnownSignal() {
        assertEquals(-30.0, AudioFeatures.dbfs(voiced(1.0, -30.0)), 0.5)
        assertEquals(AudioFeatures.SILENCE_DB, AudioFeatures.dbfs(ShortArray(512)), 0.0)
    }

    @Test
    fun pitchedFramesAreVoicedAndNoiseIsNot() {
        assertTrue(AudioFeatures.voicing(voiced(0.1, -30.0), 0, 512, 16_000) > 0.8)
        assertTrue(AudioFeatures.voicing(whisper(0.1, -30.0), 0, 512, 16_000) < 0.3)
    }

    @Test
    fun normalSpeechIsNotAWhisper() {
        val verdict = detector.classify(utterance(voiced(1.5, -25.0)))
        assertFalse(verdict.isWhisper)
        assertTrue(verdict.voicedRatio > 0.8)
    }

    @Test
    fun quietUnvoicedSpeechIsAWhisper() {
        val verdict = detector.classify(utterance(whisper(1.5, -42.0)))
        assertTrue(verdict.describe(), verdict.isWhisper)
        assertTrue(verdict.speechFrames >= 40)
        assertEquals(-42.0, verdict.speechDb, 2.0)
    }

    @Test
    fun quietNormalVoiceIsStillNotAWhisper() {
        // Speaking softly keeps the pitch; only the missing pitch makes a whisper.
        assertFalse(detector.classify(utterance(voiced(1.5, -42.0))).isWhisper)
    }

    @Test
    fun silenceHasNoSpeech() {
        val verdict = detector.classify(silence(2.0))
        assertFalse(verdict.isWhisper)
        assertEquals(0, verdict.speechFrames)
    }

    @Test
    fun loudNoiseIsNotAWhisper() {
        // Wind or rubbing the mic: unvoiced but far louder than anyone whispers.
        assertFalse(detector.classify(utterance(whisper(1.5, -12.0))).isWhisper)
    }

    @Test
    fun tooShortToJudge() {
        assertFalse(detector.classify(utterance(whisper(0.15, -42.0))).isWhisper)
    }

    @Test
    fun emptyAudio() {
        assertFalse(detector.classify(ShortArray(0)).isWhisper)
    }
}
