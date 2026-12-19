package com.nova.agent.voice.whisper

import com.nova.agent.voice.whisper.Endpointer.Status
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointerTest {
    private val frameMs = 32.0

    /** Feeds [seconds] of frames at [db]; returns the last status. */
    private fun Endpointer.feed(db: Double, seconds: Double): Status {
        var s = status
        repeat((seconds * 1000 / frameMs).toInt()) { s = offer(db, frameMs) }
        return s
    }

    @Test
    fun nobodySpeaks() {
        val e = Endpointer(noSpeechTimeoutMs = 3_000)
        assertEquals(Status.WAITING, e.feed(-70.0, 2.9))
        assertEquals(Status.NO_SPEECH, e.feed(-70.0, 0.2))
    }

    @Test
    fun speechThenPause() {
        val e = Endpointer(noSpeechTimeoutMs = 6_000)
        e.feed(-68.0, 0.5)
        assertEquals(Status.SPEAKING, e.feed(-40.0, 1.5))
        assertEquals(500.0, e.speechStartMs, frameMs)
        assertEquals(Status.SPEAKING, e.feed(-68.0, 0.9)) // a pause between words
        assertEquals(Status.DONE, e.feed(-68.0, 0.2))
        assertTrue(e.speechFrames in 45..48)
    }

    @Test
    fun shortGapsDoNotEndTheUtterance() {
        val e = Endpointer(noSpeechTimeoutMs = 6_000)
        e.feed(-68.0, 0.3)
        repeat(5) {
            e.feed(-40.0, 0.6)
            assertEquals(Status.SPEAKING, e.feed(-68.0, 0.7))
        }
    }

    @Test
    fun aClickIsNotSpeech() {
        val e = Endpointer(noSpeechTimeoutMs = 6_000)
        e.feed(-68.0, 0.5)
        e.offer(-30.0, frameMs); e.offer(-30.0, frameMs)
        assertEquals(Status.WAITING, e.feed(-68.0, 0.5))
    }

    @Test
    fun capsLongSpeech() {
        val e = Endpointer(noSpeechTimeoutMs = 6_000)
        e.feed(-68.0, 0.3) // the floor is learned from the first frames (the earcon gap in practice)
        assertEquals(Status.SPEAKING, e.feed(-40.0, 11.0))
        assertEquals(Status.DONE, e.feed(-40.0, 1.5))
    }

    @Test
    fun knownBackgroundCatchesSpeechInTheFirstFrame() {
        val unseeded = Endpointer(noSpeechTimeoutMs = 6_000)
        assertEquals(Status.WAITING, unseeded.feed(-40.0, 0.5)) // first frame taken as the room level
        val seeded = Endpointer(noSpeechTimeoutMs = 6_000, initialFloorDb = -68.0)
        assertEquals(Status.SPEAKING, seeded.feed(-40.0, 0.5))
        assertEquals(0.0, seeded.speechStartMs, 0.0)
    }

    @Test
    fun mutedMicDoesNotTurnHissIntoSpeech() {
        // Digital zeros first: the floor is clamped, so faint hiss afterwards stays "silence".
        val e = Endpointer(noSpeechTimeoutMs = 2_000)
        e.feed(AudioFeatures.SILENCE_DB, 0.5)
        assertEquals(Status.NO_SPEECH, e.feed(-75.0, 2.0))
    }

    @Test
    fun recorderKeepsALittleLeadAndCompletes() = runBlocking {
        val audio = Signals.concat(Signals.silence(1.0), Signals.whisper(1.0, -40.0), Signals.silence(1.5))
        val recorder = ClipRecorder(Endpointer(noSpeechTimeoutMs = 6_000))
        Signals.frames(audio).forEach(recorder::offer)
        val clip = recorder.done.await()
        assertNotNull(clip)
        // From ≈0.7 s (300 ms before speech) to ≈3.0 s (end of the 1 s trailing pause).
        assertEquals(2.3, clip!!.audio.size / 16_000.0, 0.15)
        assertTrue(clip.speechFrames in 28..33)
    }

    @Test
    fun recorderReturnsNullWhenNobodySpoke() = runBlocking {
        val recorder = ClipRecorder(Endpointer(noSpeechTimeoutMs = 1_000))
        Signals.frames(Signals.silence(1.5)).forEach(recorder::offer)
        assertNull(recorder.done.await())
    }

    @Test
    fun recorderFinishNowKeepsWhatWasHeard() = runBlocking {
        val recorder = ClipRecorder(Endpointer(noSpeechTimeoutMs = 6_000))
        Signals.frames(Signals.concat(Signals.silence(0.5), Signals.whisper(0.5, -40.0))).forEach(recorder::offer)
        recorder.finishNow()
        assertNotNull(recorder.done.await())
    }
}
