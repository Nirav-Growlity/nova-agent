package com.nova.agent.reminders

import com.nova.agent.context.TestSealer
import com.nova.agent.core.EventLog
import com.nova.agent.routines.triggers.AlarmPort
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemindersTest {
    private val day = LocalDate.of(2026, 12, 22)
    private val milk = Reminder("1", "buy milk", day.atTime(18, 0))
    private val mom = Reminder("2", "call Mom", day.plusDays(1).atTime(9, 15))
    private val pillsAm = Reminder("3", "take medicine", day.plusDays(1).atTime(9, 0))
    private val pillsPm = Reminder("4", "take medicine", day.plusDays(1).atTime(21, 0))
    private val all = listOf(milk, mom, pillsAm, pillsPm)

    // --- text ------------------------------------------------------------------------------

    @Test fun `reminders survive encoding, tabs and line breaks included`() {
        val odd = Reminder("5", "a\tb\nc\\d", day.atTime(0, 5))
        assertEquals(all + odd, Reminders.decode(Reminders.encode(all + odd)))
        assertTrue(Reminders.decode("junk\n1\tnot a time\tx").isEmpty())
    }

    @Test fun `times are said the way people say them`() {
        assertEquals("today at 6:00 PM", Reminders.whenText(milk.at, day))
        assertEquals("tomorrow at 9:15 AM", Reminders.whenText(mom.at, day))
        assertEquals("Fri 25 Dec at 7:00 AM", Reminders.whenText(LocalDateTime.of(2026, 12, 25, 7, 0), day))
        assertEquals("Fri 1 Jan 2027 at 7:00 AM", Reminders.whenText(LocalDateTime.of(2027, 1, 1, 7, 0), day))
    }

    @Test fun `a reminder is found by its words, its time, or both`() {
        assertEquals(listOf(milk), Reminders.find(all, "the milk reminder", day))
        assertEquals(listOf(milk), Reminders.find(all, "6 PM", day))
        assertEquals(listOf(pillsPm), Reminders.find(all, "medicine 9 PM", day))
        assertEquals(listOf(pillsAm, pillsPm), Reminders.find(all, "take medicine", day))
        assertTrue(Reminders.find(all, "dentist", day).isEmpty())
        assertTrue(Reminders.find(all, "my reminder", day).isEmpty()) // which one? not a guess
        assertEquals(listOf(milk), Reminders.find(listOf(milk), "my reminder", day))
    }

    // --- store -----------------------------------------------------------------------------

    @Test fun `the store keeps them encrypted across a restart and stops at the limit`() = runTest {
        val dir = Files.createTempDirectory("nova-reminders").toFile()
        val sealer = TestSealer()
        val first = ReminderStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        assertTrue(first.add(mom))
        assertFalse(String(File(dir, ReminderStore.FILE).readBytes(), Charsets.ISO_8859_1).contains("Mom"))
        val second = ReminderStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        second.awaitLoaded()
        assertEquals(listOf(mom), second.all.value)
        repeat(Reminders.MAX - 1) { assertTrue(second.add(milk.copy(id = "n$it"))) }
        assertFalse(second.add(milk))
        second.remove(setOf(mom.id))
        assertEquals(Reminders.MAX - 1, second.all.value.size)
    }

    // --- scheduler -------------------------------------------------------------------------

    private var zone = ZoneId.of("Asia/Kolkata")
    private var now = day.atTime(12, 0)
    private fun millis(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()

    private class FakeAlarm : AlarmPort {
        override var canExact = true
        var at: Long? = null
        var broken = false
        override fun set(atMillis: Long, exact: Boolean) { if (broken) throw IllegalStateException("too many alarms"); at = atMillis }
        override fun cancel() { at = null }
    }

    private class FakePort(var list: List<Reminder>?) : ReminderPort {
        var broken = false
        override suspend fun load() = list
        override suspend fun remove(ids: Set<String>) {
            if (broken) throw java.io.IOException("disk full")
            list = list?.filterNot { it.id in ids }
        }
    }

    private val alarm = FakeAlarm()
    private val port = FakePort(all)
    private var visible = true
    private val shown = mutableListOf<Pair<String, Boolean>>()

    private fun scheduler() = ReminderScheduler(
        port, alarm, { r, late -> visible.also { if (it) shown += r.id to late } }, { millis(now) }, { zone }, EventLog(),
    )

    @Test fun `the alarm is set for the soonest, and moves on once that one was shown`() = runTest {
        val s = scheduler()
        assertTrue(s.rearm("start"))
        assertEquals(millis(milk.at), alarm.at)
        now = milk.at
        s.rearm("reminder alarm")
        assertEquals(listOf("1" to false), shown)
        assertEquals(millis(pillsAm.at), alarm.at)
        assertEquals(listOf("2", "3", "4"), port.list!!.map { it.id })
    }

    @Test fun `one that came due while the phone was off is still shown, marked late`() = runTest {
        now = day.plusDays(3).atTime(8, 0)
        scheduler().rearm("boot")
        assertEquals(setOf("1", "2", "3", "4"), shown.map { it.first }.toSet())
        assertTrue(shown.all { it.second })
        assertNull(alarm.at)
        assertTrue(port.list!!.isEmpty())
    }

    @Test fun `with notifications off it is kept, shown later, and never sets an alarm in the past`() = runTest {
        port.list = listOf(milk)
        now = milk.at.plusMinutes(5)
        visible = false
        val s = scheduler()
        s.rearm("reminder alarm")
        assertNull(alarm.at)
        assertEquals(listOf(milk), port.list)
        visible = true
        s.rearm("app start")
        assertEquals(listOf("1" to true), shown)
        assertTrue(port.list!!.isEmpty())
    }

    @Test fun `one that can't be removed isn't shown twice`() = runTest {
        port.list = listOf(milk)
        port.broken = true
        now = milk.at
        val s = scheduler()
        s.rearm("reminder alarm")
        s.rearm("clock change")
        assertEquals(1, shown.size)
        assertNull(alarm.at)
        port.broken = false
        s.rearm("app start")
        assertEquals(1, shown.size)
        assertTrue(port.list!!.isEmpty())
    }

    @Test fun `an unreadable list leaves the alarm that is set alone`() = runTest {
        alarm.at = 42
        port.list = null
        assertFalse(scheduler().rearm("start"))
        assertEquals(42L, alarm.at)
    }

    @Test fun `a failing alarm is reported, and due ones are still shown`() = runTest {
        alarm.broken = true
        now = milk.at
        assertFalse(scheduler().rearm("reminder alarm"))
        assertEquals(listOf("1" to false), shown)
    }

    @Test fun `6 PM stays 6 PM in another time zone`() = runTest {
        zone = ZoneId.of("Europe/London")
        scheduler().rearm("time zone change")
        assertEquals(milk.at.atZone(ZoneId.of("Europe/London")).toInstant().toEpochMilli(), alarm.at)
    }
}
