package com.nova.agent.context

import com.nova.agent.audio.AudioMode
import com.nova.agent.pipeline.WhisperRouting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietHoursTest {
    private fun at(h: Int, m: Int = 0) = h * 60 + m

    @Test fun `parses common forms`() {
        assertEquals("22:00-07:00", QuietHours.parse("22:00-07:00")?.format())
        assertEquals("22:00-07:00", QuietHours.parse("22:00 – 7:00")?.format())
        assertEquals("13:30-15:00", QuietHours.parse("13:30 to 15:00")?.format())
        assertNull(QuietHours.parse("late"))
        assertNull(QuietHours.parse("25:00-07:00"))
        assertNull(QuietHours.parse("22:00-22:00")) // start = end means nothing (or everything): refused
    }

    @Test fun `across midnight`() {
        val q = QuietHours.parse("22:00-07:00")!!
        assertTrue(q.isQuiet(at(23)))
        assertTrue(q.isQuiet(at(0)))
        assertTrue(q.isQuiet(at(6, 59)))
        assertFalse(q.isQuiet(at(7)))
        assertFalse(q.isQuiet(at(21, 59)))
        assertTrue(q.isQuiet(at(22)))
    }

    @Test fun `within a day`() {
        val q = QuietHours.parse("13:00-15:00")!!
        assertTrue(q.isQuiet(at(14)))
        assertFalse(q.isQuiet(at(15)))
        assertFalse(q.isQuiet(at(12, 59)))
    }

    @Test fun `quiet hours lower Phone-mode replies and leave earphones alone`() {
        assertEquals(WhisperRouting.QUIET_HOURS_VOLUME, WhisperRouting.replyVolume(AudioMode.PHONE, whispered = false, phoneVolume = 0.8f, quietHours = true))
        assertEquals(0.1f, WhisperRouting.replyVolume(AudioMode.PHONE, whispered = false, phoneVolume = 0.1f, quietHours = true))
        assertEquals(1f, WhisperRouting.replyVolume(AudioMode.EARPHONE, whispered = false, phoneVolume = 0.8f, quietHours = true))
        // A whisper is still the stricter rule.
        assertNull(WhisperRouting.replyVolume(AudioMode.PHONE, whispered = true, phoneVolume = 0.8f, quietHours = true))
        assertEquals(0.8f, WhisperRouting.replyVolume(AudioMode.PHONE, whispered = false, phoneVolume = 0.8f))
    }
}
