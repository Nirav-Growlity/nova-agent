package com.nova.agent.voice

import com.nova.agent.policy.ActionPolicy
import com.nova.agent.voice.speaker.SpeakerScoring
import com.nova.agent.voice.speaker.SpeechSegment
import com.nova.agent.voice.speaker.SpeechTrim
import com.nova.agent.voice.speaker.VoiceCalibration
import com.nova.agent.voice.speaker.VoiceEmbedder
import com.nova.agent.voice.speaker.VoiceMatcher
import com.nova.agent.voice.speaker.VoiceProfileKind
import com.nova.agent.voice.speaker.VoiceProfileStore
import com.nova.agent.voice.speaker.VoiceprintEnroller
import com.nova.agent.voice.speaker.VoiceprintFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** The voice check without the model: a fake embedder stands in, and every doubt must fail closed. */
class VoiceMatcherTest {
    private val owner = floatArrayOf(1f, 0f, 0f)
    private val stranger = floatArrayOf(0f, 1f, 0f)

    private class Fake(var next: (ShortArray) -> FloatArray?) : VoiceEmbedder {
        override val modelId = "fake"
        override fun embed(audio: ShortArray) = next(audio)
    }

    private fun print(vector: FloatArray = owner, model: String = "fake", kind: VoiceProfileKind = VoiceProfileKind.PHONE_NORMAL) =
        VoiceProfileStore.Loaded.Ok(kind, VoiceprintFormat.Voiceprint(model, vector))

    /** Syllable-like bursts: 0.3 s of tone, 0.1 s of near silence. */
    private fun speech(seconds: Double, amplitude: Int = 6_000) = ShortArray((seconds * 16_000).toInt()) {
        val loud = it % 6_400 < 4_800
        ((if (loud) amplitude else 5) * sin(2 * PI * 180 * it / 16_000)).toInt().toShort()
    }

    private fun check(audio: ShortArray, embedder: VoiceEmbedder, vararg prints: VoiceProfileStore.Loaded.Ok, segment: SpeechSegment = SpeechSegment.UTTERANCE) =
        VoiceMatcher.score(audio, segment, prints.toList(), embedder)

    private fun decide(scored: VoiceMatcher.Scored) =
        SpeakerScoring.decide(SpeakerScoring.summarize((scored as VoiceMatcher.Scored.Done).perWindow), 0.3f, whisper = false, engine = "t")

    @Test
    fun theOwnerPassesAndAStrangerIsRejected() {
        val mine = decide(check(speech(3.0), Fake { owner }, print()))
        assertTrue(mine.accepted && mine.confidence >= ActionPolicy.WHISPER_CONFIDENCE)
        val other = decide(check(speech(3.0), Fake { stranger }, print()))
        assertEquals(false, other.accepted)
        assertEquals(0f, other.confidence, 0f)
    }

    @Test
    fun silenceSteadyNoiseAndShortSpeechAreUnverified() {
        val hum = ShortArray(48_000) { (3_000 * sin(2 * PI * 100 * it / 16_000)).toInt().toShort() }
        for (audio in listOf(ShortArray(48_000), hum, speech(0.3), ShortArray(0))) {
            for (segment in SpeechSegment.entries) {
                val c = decide(check(audio, Fake { owner }, print(), segment = segment))
                assertNull(c.score)
                assertEquals(0f, c.confidence, 0f)
            }
        }
    }

    @Test
    fun aModelThatGivesNothingIsUnverified() {
        assertEquals(0f, decide(check(speech(3.0), Fake { null }, print())).confidence, 0f)
    }

    @Test
    fun noUsableVoiceprintFails() {
        assertTrue(check(speech(3.0), Fake { owner }) is VoiceMatcher.Scored.Failed)
        assertTrue(check(speech(3.0), Fake { owner }, print(model = "older")) is VoiceMatcher.Scored.Failed)
        assertTrue(check(speech(3.0), Fake { owner }, print(vector = FloatArray(3))) is VoiceMatcher.Scored.Failed)
        assertTrue(check(speech(3.0), Fake { owner }, print(vector = floatArrayOf(1f, 0f))) is VoiceMatcher.Scored.Failed)
    }

    @Test
    fun aBrokenEmbeddingNeverScores() {
        assertTrue(check(speech(3.0), Fake { floatArrayOf(Float.NaN, 0f, 0f) }, print()) is VoiceMatcher.Scored.Failed)
    }

    @Test
    fun someoneElseFinishingTheSentenceLowersTheConfidence() {
        var window = 0
        val c = decide(check(speech(4.0), Fake { if (window++ == 0) stranger else owner }, print()))
        assertTrue(c.accepted)
        assertEquals(0f, c.confidence, 0f)
    }

    @Test
    fun theWakeCheckOnlyLooksAtTheEndOfThePreRoll() {
        val sizes = mutableListOf<Int>()
        check(speech(3.0), Fake { sizes += it.size; owner }, print(), segment = SpeechSegment.WAKE_WORD)
        assertEquals(1, sizes.size)
        assertTrue(sizes[0] <= VoiceMatcher.WAKE_WINDOW)
    }

    @Test
    fun theBestOfTwoVoiceprintsForTheMicCounts() {
        val scored = check(speech(3.0), Fake { owner }, print(stranger), print(owner, kind = VoiceProfileKind.PHONE_WHISPER))
        val summary = SpeakerScoring.summarize((scored as VoiceMatcher.Scored.Done).perWindow)!!
        assertEquals(VoiceProfileKind.PHONE_WHISPER, scored.kinds[summary.bestProfile])
    }

    @Test
    fun trimmingDropsPausesAndKeepsSpeech() {
        val out = SpeechTrim.speechOnly(speech(4.0))
        assertEquals(3.0 * 16_000, out.size.toDouble(), 2_000.0)
        assertEquals(0, SpeechTrim.speechOnly(ShortArray(32_000)).size)
    }

    // ---- calibration

    @Test
    fun calibrationRisesFromZeroToOneAndTreatsRubbishAsZero() {
        val scores = (-100..100).map { VoiceCalibration.score(it / 100f) }
        assertEquals(scores.sorted(), scores)
        assertEquals(0f, scores.first(), 0f)
        assertEquals(1f, scores.last(), 0f)
        assertEquals(0f, VoiceCalibration.score(Float.NaN), 0f)
    }

    @Test
    fun calibrationKeepsMeasuredStrangersOutAndOwnersIn() {
        // Cosines measured on test voices (README): strangers' median and 99th percentile, the
        // owner's median on "Hey Nova" and on a sentence.
        assertTrue(VoiceCalibration.score(0.10f) < 0.3f)
        assertTrue(VoiceCalibration.score(0.37f) < ActionPolicy.LOW_CONFIDENCE)
        assertTrue(VoiceCalibration.score(0.45f) >= ActionPolicy.LOW_CONFIDENCE)
        assertTrue(VoiceCalibration.score(0.45f) < ActionPolicy.WHISPER_CONFIDENCE)
        assertTrue(VoiceCalibration.score(0.60f) >= ActionPolicy.WHISPER_CONFIDENCE)
    }

    // ---- enrollment

    private fun feed(e: VoiceprintEnroller, seconds: Double) = speech(seconds).toList().chunked(512).forEach { e.offer(it.toShortArray()) }

    @Test
    fun enrollmentAveragesOneConsistentVoice() {
        val e = VoiceprintEnroller(Fake { floatArrayOf(2f, 0f, 0f) }, pieces = 4)
        feed(e, 8.0)
        assertTrue(e.percent in 40f..70f)
        assertNull("not finished yet", e.finish())
        feed(e, 12.0)
        assertTrue(e.done)
        assertEquals(100f, e.percent, 0f)
        val print = e.finish()
        assertNotNull(print)
        assertEquals("fake", print!!.modelId)
        assertArrayEquals(owner, print.vector, 1e-4f)
    }

    @Test
    fun enrollmentDoesNotCountSilence() {
        val e = VoiceprintEnroller(Fake { owner })
        repeat(1_000) { e.offer(ShortArray(512)) }
        assertEquals(0f, e.percent, 0f)
        assertNull(e.finish())
    }

    @Test
    fun enrollmentRefusesAMixOfVoices() {
        var n = 0
        val e = VoiceprintEnroller(Fake { if (n++ % 2 == 0) owner else stranger }, pieces = 4)
        feed(e, 24.0)
        assertTrue(e.done)
        assertNull(e.finish())
    }

    @Test
    fun enrollmentRefusesTwoPeopleTakingTurns() {
        for (strangerFrom in 3..5) {
            var n = 0
            val e = VoiceprintEnroller(Fake { if (n++ < strangerFrom) owner else stranger }, pieces = 8)
            feed(e, 40.0)
            assertTrue(e.done)
            assertNull("$strangerFrom of 8", e.finish())
        }
    }

    @Test
    fun enrollmentLeavesOutOneOddPiece() {
        var n = 0
        val e = VoiceprintEnroller(Fake { if (n++ == 1) stranger else owner }, pieces = 8)
        feed(e, 40.0)
        assertArrayEquals(owner, e.finish()!!.vector, 1e-4f)
    }
}
