package com.nova.agent.routines.triggers

import com.nova.agent.routines.TriggerEvent
import java.time.DayOfWeek
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a time trigger fires next. Pure; the device zone is passed in. */
class TriggerTimesTest {
    private val india = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")
    private val weekdays = setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY)
    private val everyDay = DayOfWeek.entries.toSet()
    private val seven = TriggerEvent.Weekly(LocalTime.of(7, 0), weekdays)

    private fun at(zone: ZoneId, y: Int, m: Int, d: Int, h: Int, min: Int) = ZonedDateTime.of(LocalDateTime.of(y, m, d, h, min), zone)

    @Test fun `weekdays at 7 skip the weekend`() {
        // Fri 25 Dec 2026, 08:00 → Mon 28 Dec, 07:00.
        assertEquals(at(india, 2026, 12, 28, 7, 0), TriggerTimes.next(seven, at(india, 2026, 12, 25, 8, 0)))
        // Sat and Sun too.
        assertEquals(at(india, 2026, 12, 28, 7, 0), TriggerTimes.next(seven, at(india, 2026, 12, 26, 6, 0)))
        assertEquals(MONDAY, TriggerTimes.next(seven, at(india, 2026, 12, 27, 23, 59))!!.dayOfWeek)
    }

    @Test fun `a time still ahead today is today, one already past is the next matching day`() {
        assertEquals(at(india, 2026, 12, 21, 7, 0), TriggerTimes.next(seven, at(india, 2026, 12, 21, 6, 59))) // Mon
        assertEquals(at(india, 2026, 12, 22, 7, 0), TriggerTimes.next(seven, at(india, 2026, 12, 21, 7, 30)))
        // Strictly after: exactly 07:00 is already "handled".
        assertEquals(at(india, 2026, 12, 22, 7, 0), TriggerTimes.next(seven, at(india, 2026, 12, 21, 7, 0)))
        val weekend = TriggerEvent.Weekly(LocalTime.of(9, 30), setOf(SATURDAY, SUNDAY))
        assertEquals(at(india, 2026, 12, 26, 9, 30), TriggerTimes.next(weekend, at(india, 2026, 12, 21, 10, 0)))
    }

    @Test fun `7 am stays 7 am local across a daylight-saving change`() {
        val daily = TriggerEvent.Weekly(LocalTime.of(7, 0), everyDay)
        // US clocks go forward on Sun 8 Mar 2026 and back on Sun 1 Nov 2026.
        val sat = at(newYork, 2026, 3, 7, 8, 0)
        val sun = TriggerTimes.next(daily, sat)!!
        assertEquals(LocalTime.of(7, 0), sun.toLocalTime())
        assertEquals(ZoneOffset.ofHours(-4), sun.offset)
        val satSeven = TriggerTimes.next(daily, sat.minusDays(1))!! // Sat 07:00 EST
        assertEquals(23L * 3600, sun.toEpochSecond() - satSeven.toEpochSecond())
        val fallBack = TriggerTimes.next(daily, at(newYork, 2026, 10, 31, 8, 0))!!
        assertEquals(LocalTime.of(7, 0), fallBack.toLocalTime())
        assertEquals(ZoneOffset.ofHours(-5), fallBack.offset)
    }

    @Test fun `a time inside the spring-forward gap moves forward, and the repeated hour fires once`() {
        val gap = TriggerEvent.Weekly(LocalTime.of(2, 30), everyDay)
        val inGap = TriggerTimes.next(gap, at(newYork, 2026, 3, 8, 0, 0))!!
        assertEquals(LocalDate.of(2026, 3, 8), inGap.toLocalDate())
        assertEquals(LocalTime.of(3, 30), inGap.toLocalTime())

        val twice = TriggerEvent.Weekly(LocalTime.of(1, 30), everyDay)
        val first = TriggerTimes.next(twice, at(newYork, 2026, 11, 1, 0, 0))!!
        assertEquals(ZoneOffset.ofHours(-4), first.offset) // the earlier of the two 01:30s
        assertEquals(LocalDate.of(2026, 11, 2), TriggerTimes.next(twice, first)!!.toLocalDate()) // not the second 01:30
    }

    @Test fun `a device time-zone change moves the fire to the new local time`() {
        val instant = at(india, 2026, 12, 21, 6, 0).toInstant()
        val inIndia = TriggerTimes.next(seven, instant.atZone(india))!!
        val inLondon = TriggerTimes.next(seven, instant.atZone(ZoneId.of("Europe/London")))!!
        assertEquals(LocalTime.of(7, 0), inIndia.toLocalTime())
        assertEquals(LocalTime.of(7, 0), inLondon.toLocalTime())
        assertEquals(5L * 3600 + 30 * 60, inLondon.toEpochSecond() - inIndia.toEpochSecond())
    }

    @Test fun `once fires at its date and time, and never after`() {
        val once = TriggerEvent.Once(LocalDate.of(2026, 12, 21), LocalTime.of(18, 30))
        assertEquals(at(india, 2026, 12, 21, 18, 30), TriggerTimes.next(once, at(india, 2026, 12, 21, 9, 0)))
        assertNull(TriggerTimes.next(once, at(india, 2026, 12, 21, 18, 30)))
        assertNull(TriggerTimes.next(once, at(india, 2026, 12, 22, 9, 0)))
    }

    @Test fun `a weekly trigger with no days and a place trigger have no fire time`() {
        assertNull(TriggerTimes.next(TriggerEvent.Weekly(LocalTime.of(7, 0), emptySet()), at(india, 2026, 12, 21, 6, 0)))
        assertNull(TriggerTimes.next(TriggerEvent.Place("work", arriving = true), at(india, 2026, 12, 21, 6, 0)))
    }

    @Test fun `the latest occurrence at or before now`() {
        val daily = TriggerEvent.Weekly(LocalTime.of(7, 0), everyDay)
        assertEquals(at(india, 2026, 12, 21, 7, 0), TriggerTimes.latestBetween(daily, at(india, 2026, 12, 19, 8, 0), at(india, 2026, 12, 21, 7, 5)))
        assertNull(TriggerTimes.latestBetween(daily, at(india, 2026, 12, 21, 7, 0), at(india, 2026, 12, 21, 7, 5)))
    }
}
