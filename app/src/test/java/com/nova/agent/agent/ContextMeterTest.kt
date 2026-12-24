package com.nova.agent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextMeterTest {
    @Test fun `what was added counts as one token per byte until the API says the real number`() {
        val meter = ContextMeter(fixed = 1_000)
        meter.add("a".repeat(500))
        assertTrue(meter.size in 1_500..1_600)
        meter.counted(input = 700, output = 50)
        assertEquals(750, meter.size)
        meter.add("\u0926".repeat(100)) // three bytes each
        assertTrue(meter.size >= 1_050)
        assertEquals(700, meter.peak)
    }

    @Test fun `a phone picture is about 700 tokens`() = assertEquals(18L * 39, ContextMeter.pictureTokens(501, 1092))

    @Test fun `starting over and going back`() {
        val meter = ContextMeter(fixed = 1_000)
        meter.counted(50_000, 500)
        meter.startOver()
        assertEquals(1_000, meter.size)
        meter.counted(20_000, 100)
        val before = meter.size
        meter.add("x".repeat(9_000))
        meter.backTo(before)
        assertEquals(before, meter.size)
    }

    @Test fun `cut text always fits, in any script`() {
        for (text in listOf("a".repeat(50_000), "\u0926\u0942\u0927 ".repeat(20_000), "\ud83d\ude00".repeat(20_000))) {
            for (room in listOf(200L, 5_000L, 20_000L)) assertTrue(ContextMeter.bound(ContextMeter.clip(text, room)) <= room)
        }
        assertEquals("short", ContextMeter.clip("short", 200))
    }
}
