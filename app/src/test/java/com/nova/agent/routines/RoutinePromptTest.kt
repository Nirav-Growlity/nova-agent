package com.nova.agent.routines

import com.nova.agent.agent.SystemPrompt
import com.nova.agent.core.EventLog
import com.nova.agent.tools.NextAlarmText
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RoutinePromptTest {
    @Test fun `the run_routine definition never contains routine names (cached tools block)`() {
        val runner = RoutineRunner(EventLog())
        val a = RunRoutineTool({ emptyList() }, runner).definition
        val b = RunRoutineTool({ listOf(Routine("r", "Secret plan", listOf(RoutineStep("next_alarm", emptyMap())))) }, runner).definition
        assertEquals(a, b)
        assertFalse(b.toString().contains("Secret plan"))
    }

    @Test fun `the system prompt has no per-request data`() {
        assertFalse(Regex("\\b20\\d\\d\\b").containsMatchIn(SystemPrompt.TEXT)) // no dates
        assertFalse(SystemPrompt.TEXT.contains("\${"))
    }

    @Test fun `next alarm is said as a day and a time`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 12, 21, 22, 0, 0, 0, zone)
        fun at(days: Long, h: Int, m: Int) = now.plusDays(days).withHour(h).withMinute(m).toInstant().toEpochMilli()
        val nowMs = now.toInstant().toEpochMilli()
        assertEquals("The next alarm rings today at 11:30 PM.", NextAlarmText.describe(at(0, 23, 30), nowMs, zone))
        assertEquals("The next alarm rings tomorrow at 6:30 AM.", NextAlarmText.describe(at(1, 6, 30), nowMs, zone))
        assertEquals("The next alarm rings Thu 24 Dec at 7:00 AM.", NextAlarmText.describe(at(3, 7, 0), nowMs, zone))
        assertEquals("No alarm is set.", NextAlarmText.describe(null, nowMs, zone))
    }
}
