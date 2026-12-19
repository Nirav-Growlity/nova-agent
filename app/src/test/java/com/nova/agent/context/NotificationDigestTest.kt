package com.nova.agent.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDigestTest {
    private val now = 1_000_000_000L

    private fun item(app: String, title: String, text: String, minutesAgo: Long = 1) =
        NotificationItem("pkg.$app", app, title, text, now - minutesAgo * 60_000)

    @Test fun `OTPs are hidden`() {
        assertEquals("Your OTP is [code hidden]. Do not share.", NotificationDigest.redact("Your OTP is 482913. Do not share."))
        assertEquals("[code hidden] is your verification code", NotificationDigest.redact("123 456 is your verification code"))
        assertEquals("G-[code hidden] is your Google code", NotificationDigest.redact("G-834512 is your Google code"))
    }

    @Test fun `ordinary numbers stay when nothing mentions a code`() {
        val text = "Order 12345 arrives at 5 pm, ₹1499"
        assertEquals(text, NotificationDigest.redact(text))
    }

    @Test fun `a code word in the title hides digits in the text`() {
        val out = NotificationDigest.format(listOf(item("Messages", "Your one-time password", "Use 7712 to log in")), now)
        assertFalse(out.contains("7712"))
        assertTrue(out.contains("[code hidden]"))
    }

    @Test fun `phone numbers are always hidden, dates and amounts are not`() {
        assertEquals("Missed call from [number hidden]", NotificationDigest.redact("Missed call from +91 98450 12345"))
        assertEquals("[number hidden]: running late", NotificationDigest.redact("+91\u00A098450\u00A012345: running late"))
        assertEquals("Call [number hidden] for your PIN reset", NotificationDigest.redact("Call (080) 4123-4567 for your PIN reset"))
        assertEquals("Meeting on 19-12-2026 at 5", NotificationDigest.redact("Meeting on 19-12-2026 at 5"))
        assertEquals("Paid ₹1,49,999 to Zepto", NotificationDigest.redact("Paid ₹1,49,999 to Zepto"))
    }

    @Test fun `newest first, capped, with app and age`() {
        val items = (1..15).map { item("WhatsApp", "Person $it", "hi $it", minutesAgo = it.toLong()) }
        val lines = NotificationDigest.format(items, now).lines()
        assertEquals(NotificationDigest.MAX_ITEMS, lines.size)
        assertEquals("- WhatsApp · 1 min ago · Person 1: hi 1", lines.first())
    }

    @Test fun `long text is cut`() {
        val out = NotificationDigest.format(listOf(item("Gmail", "Newsletter", "x".repeat(1000))), now)
        assertTrue(out.length < NotificationDigest.MAX_TEXT + 60)
    }

    @Test fun `filter by app is fuzzy`() {
        val items = listOf(item("WhatsApp", "A", "a"), item("Gmail", "B", "b"))
        assertEquals(listOf("WhatsApp"), NotificationDigest.filterByApp(items, "whats app").map { it.appLabel })
        assertEquals(listOf("Gmail"), NotificationDigest.filterByApp(items, "gmail").map { it.appLabel })
        assertEquals(2, NotificationDigest.filterByApp(items, null).size)
    }

    @Test fun `ages read naturally`() {
        assertEquals("just now", NotificationDigest.age(10_000))
        assertEquals("5 min ago", NotificationDigest.age(5 * 60_000))
        assertEquals("2 h ago", NotificationDigest.age(130 * 60_000))
        assertEquals("1 d ago", NotificationDigest.age(25 * 3_600_000L))
    }
}
