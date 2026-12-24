package com.nova.agent.audio

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChimeTest {
    private val lead = Chime.SAMPLE_RATE * Chime.LEAD_IN_MS / 1000

    private fun peak(s: ShortArray) = s.maxOf { abs(it.toInt()) }

    /** The earbuds miss the first moments after the voice link comes up. */
    @Test
    fun startsWithSilenceThenPlaysTwoNotes() {
        val s = Chime.listening(quiet = false)
        assertEquals(0, peak(s.copyOfRange(0, lead)))
        assertEquals(lead + 2 * Chime.SAMPLE_RATE * Chime.NOTE_MS / 1000, s.size)
        assertTrue(peak(s) > 20_000)
    }

    @Test
    fun quietIsQuieterButNotSilent() {
        val quiet = peak(Chime.listening(quiet = true))
        assertTrue(quiet in 2_000..6_000)
    }

    @Test
    fun endsWithoutAClickAndTheTwoSoundsDiffer() {
        val s = Chime.listening(quiet = false)
        assertTrue(abs(s.last().toInt()) < 500)
        assertFalse(s.contentEquals(Chime.giveUp(quiet = false)))
    }
}
