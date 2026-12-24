package com.nova.agent.pipeline

import com.nova.agent.pipeline.TalkOver.Step
import com.nova.agent.voice.whisper.AudioFeatures
import com.nova.agent.voice.whisper.Signals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkOverTest {
    private var speech = false
    private val over = TalkOver({ if (speech) 0.95f else 0.05f })
    private val quiet = Signals.frames(Signals.silence(4.0, -65.0))
    private val loud = Signals.frames(Signals.voiced(4.0, -25.0))
    private val faint = Signals.frames(Signals.voiced(4.0, -61.0))

    /** Feeds [ms] of frames and returns every step that wasn't NOTHING. */
    private fun feed(frames: List<ShortArray>, ms: Int, isSpeech: Boolean): List<Step> {
        speech = isSpeech
        return frames.take(ms / 32).map(over::offer).filter { it != Step.NOTHING }
    }

    @Test
    fun talkingIsNoticedThenDecided() {
        assertEquals(emptyList<Step>(), feed(quiet, 1_000, false))
        assertEquals(listOf(Step.MAYBE), feed(loud, 260, true))
        assertTrue(over.hearing)
        assertEquals(listOf(Step.DECIDE), feed(loud, 420, true).take(1))
        // The clip has the start of the sentence, and a bit of the room before it.
        val seconds = over.clip().sumOf { it.size } / 16_000.0
        assertTrue("$seconds", seconds in 0.9..1.4)
        assertEquals(loud.first().toList(), over.clip().first { AudioFeatures.dbfs(it) > -40 }.toList())
    }

    @Test
    fun aFirstWordFollowedByAPauseIsKept() {
        feed(quiet, 2_000, false)
        assertEquals(emptyList<Step>(), feed(loud, 160, true)) // "wait,"
        assertEquals(emptyList<Step>(), feed(quiet, 480, false))
        assertEquals(listOf(Step.MAYBE, Step.DECIDE), feed(loud, 700, true).take(2))
        val levels = over.clip().map { AudioFeatures.dbfs(it) > -40 }
        assertEquals(8, levels.indexOf(true)) // a quarter of a second of the room, then the first word
        assertEquals(5, levels.drop(8).indexOf(false))
    }

    @Test
    fun aShortWordIsDecidedWhenItEnds() {
        feed(quiet, 1_000, false)
        assertEquals(listOf(Step.MAYBE), feed(loud, 300, true))
        assertEquals(listOf(Step.DECIDE), feed(quiet, 330, false).take(1))
    }

    @Test
    fun aCoughIsNothing() {
        feed(quiet, 1_000, false)
        assertEquals(emptyList<Step>(), feed(loud, 160, true))
        assertEquals(emptyList<Step>(), feed(quiet, 1_000, false))
        assertFalse(over.hearing)
    }

    @Test
    fun soundThatIsNotSpeechIsNothing() {
        feed(quiet, 1_000, false)
        assertEquals(emptyList<Step>(), feed(loud, 3_000, false))
    }

    @Test
    fun novasOwnVoiceLeakingFaintlyIsNothing() {
        feed(quiet, 1_000, false)
        assertEquals(emptyList<Step>(), feed(faint, 3_000, true))
    }

    @Test
    fun watchesAfreshAfterAFalseAlarm() {
        feed(quiet, 1_000, false)
        feed(loud, 700, true)
        over.again()
        assertEquals(emptyList<Step>(), feed(quiet, 500, false))
        assertEquals(listOf(Step.MAYBE), feed(loud, 260, true))
    }

    @Test
    fun anUnclearStartIsLookedAtAgainWithTheRest() {
        feed(quiet, 1_000, false)
        feed(loud, 260, true)
        assertEquals(listOf(Step.DECIDE), feed(loud, 420, true).take(1))
        val first = over.clip().size
        speech = true
        assertEquals(Step.NOTHING, over.lookAgain(loud.take(5))) // not enough more yet
        assertEquals(listOf(Step.DECIDE), feed(loud, 640, true).take(1))
        assertTrue(over.clip().size >= first + 18) // the whole sentence, not just the new part
        // What came in while the first look took long is enough at once, and nothing of it is lost.
        val second = over.clip().size
        assertEquals(Step.DECIDE, over.lookAgain(loud.take(30)))
        assertEquals(second + 30, over.clip().size)
    }

    @Test
    fun aSentenceThatEndsAfterTheFirstLookIsLookedAtOnceMore() {
        feed(quiet, 1_000, false)
        feed(loud, 700, true)
        speech = true
        over.lookAgain(loud.take(5))
        assertEquals(listOf(Step.DECIDE), feed(quiet, 330, false))
        speech = false
        assertEquals(Step.NOTHING, over.lookAgain(emptyList())) // nothing new since
        assertEquals(listOf(Step.FALSE_ALARM), feed(quiet, 400, false))
    }

    @Test
    fun someoneElseTalkingOnIsIgnoredUntilTheyPause() {
        feed(quiet, 1_000, false)
        assertEquals(listOf(Step.MAYBE, Step.DECIDE), feed(loud, 700, true).take(2))
        speech = true
        assertEquals(Step.DECIDE, over.lookAgain(loud.take(30)))
        assertEquals(Step.DECIDE, over.lookAgain(loud.take(30)))
        assertEquals(Step.NOTHING, over.lookAgain(loud.take(30))) // the third no
        assertEquals(emptyList<Step>(), feed(loud, 3_000, true))
        assertFalse(over.hearing)
        feed(quiet, 700, false)
        assertEquals(listOf(Step.MAYBE), feed(loud, 260, true))
    }

    @Test
    fun afterTwoFalseAlarmsNovaNoLongerPausesButStillListens() {
        repeat(2) {
            feed(quiet, 1_000, false)
            assertEquals(Step.MAYBE, feed(loud, 700, true).first())
            speech = false
            over.lookAgain(emptyList())
            assertEquals(listOf(Step.FALSE_ALARM), feed(quiet, 500, false))
        }
        feed(quiet, 500, false)
        assertEquals(Step.DECIDE, feed(loud, 700, true).first())
    }

    @Test
    fun wordForWordIsStricterThanEcho() {
        val text = "Sending to Priyanka."
        assertTrue(TalkOver.repeats("sending to", text))
        assertTrue(TalkOver.repeats("Priyanka", text))
        assertFalse(TalkOver.repeats("to Priya", text))
        assertFalse(TalkOver.repeats("not to Priyanka", text))
        assertFalse(TalkOver.repeats("", text))
        assertFalse(TalkOver.repeats("I am sending to Priyanka now", text))
    }

    @Test
    fun echoOfNovasOwnWords() {
        val reply = "It's 28 degrees in Bengaluru, with some rain in the evening."
        assertTrue(TalkOver.isEcho("degrees in Bengaluru", reply))
        assertTrue(TalkOver.isEcho("rees in Bengalur with some", reply)) // cut at the edges
        assertTrue(TalkOver.isEcho("", reply)) // no words at all: not the user
        assertFalse(TalkOver.isEcho("no wait what about tomorrow", reply))
        assertFalse(TalkOver.isEcho("stop", reply))
        assertFalse(TalkOver.isEcho("play Steph Bohrer's vlog", reply))
    }
}
