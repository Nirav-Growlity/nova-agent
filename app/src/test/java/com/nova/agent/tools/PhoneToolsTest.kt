package com.nova.agent.tools

import com.nova.agent.agent.AgentSession
import com.nova.agent.agent.PlainText
import com.nova.agent.exec.DialTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneToolsTest {
    private val emergency = setOf("112", "100", "108")
    private fun classify(n: String) = DialTarget.classify(n) { it in emergency }

    @Test fun `ordinary numbers are dialled`() {
        assertEquals(DialTarget.Normal("+91 98450 12345"), classify("+91 98450 12345"))
        assertEquals(DialTarget.Normal("(080) 4123-4567"), classify("(080) 4123-4567"))
        assertEquals(DialTarget.Normal("+91\u00A098450\u00A012345"), classify("+91\u00A098450\u00A012345"))
    }

    @Test fun `emergency numbers open the dialer instead`() {
        assertEquals(DialTarget.Emergency("112"), classify("112"))
        assertEquals(DialTarget.Emergency("108"), classify(" 108 "))
    }

    @Test fun `USSD codes and short codes are refused`() {
        assertEquals(DialTarget.Code, classify("*123#"))
        assertEquals(DialTarget.Code, classify("*#06#"))
        assertEquals(DialTarget.Code, classify("121"))
        assertEquals(DialTarget.Code, classify("199"))
    }

    @Test fun `text that isn't a number is invalid`() {
        assertEquals(DialTarget.Invalid, classify("call me"))
        assertEquals(DialTarget.Invalid, classify(""))
        assertEquals(DialTarget.Invalid, classify("98450;12345"))
    }

    @Test fun `alarm times and timer lengths read naturally`() {
        assertEquals("6:30 AM", ClockText.time(6, 30))
        assertEquals("12:00 AM", ClockText.time(0, 0))
        assertEquals("12:05 PM", ClockText.time(12, 5))
        assertEquals("11:59 PM", ClockText.time(23, 59))
        assertEquals("10 minutes", ClockText.duration(600))
        assertEquals("1 hour 1 minute 1 second", ClockText.duration(3661))
        assertEquals("45 seconds", ClockText.duration(45))
    }

    @Test fun `music app choice`() {
        val handlers = setOf("com.spotify.music", "com.jio.media.jiobeats", "org.other.player")
        assertEquals("com.spotify.music", MusicApp.pick(null, handlers))
        assertEquals("com.jio.media.jiobeats", MusicApp.pick(MusicApp.JIOSAAVN, handlers))
        assertNull(MusicApp.pick(MusicApp.GAANA, handlers))
        assertEquals("org.other.player", MusicApp.pick(null, setOf("org.other.player")))
        assertNull(MusicApp.pick(null, emptySet()))
    }

    @Test fun `tool input reads integers from numbers or strings`() {
        val input = ToolInput(mapOf("a" to 7, "b" to "8", "c" to 9.0, "d" to "x"))
        assertEquals(7, input.int("a"))
        assertEquals(8, input.int("b"))
        assertEquals(9, input.int("c"))
        assertNull(input.int("d"))
        assertNull(input.int("missing"))
    }

    @Test fun `empty-looking strings count as missing`() {
        val input = ToolInput(mapOf("a" to "\"\"", "b" to "  ", "c" to " WhatsApp ", "d" to "''"))
        assertNull(input.string("a"))
        assertNull(input.string("b"))
        assertEquals("WhatsApp", input.string("c"))
        assertNull(input.string("d"))
    }

    @Test fun `markdown is removed from replies`() {
        assertEquals("- Shruti Menon (9 min ago): hi", PlainText.of("* **Shruti Menon** (9 min ago): hi"))
        assertEquals("Done.\nNext", PlainText.of("## Done.\n__Next__"))
        assertEquals("2 * 3 = 6", PlainText.of("2 * 3 = 6"))
    }

    @Test fun `session keeps the user's words and the untrusted mark until reset`() {
        val session = AgentSession()
        session.addUserWords(listOf("call shooty", " "))
        assertEquals(listOf("call shooty"), session.userWords())
        assertFalse(session.untrustedContentSeen)
        session.markUntrusted()
        assertTrue(session.untrustedContentSeen)
        repeat(150) { session.addUserWords(listOf("w$it")) }
        assertEquals(100, session.userWords().size)
        session.reset()
        assertFalse(session.untrustedContentSeen)
        assertTrue(session.userWords().isEmpty())
    }
}
