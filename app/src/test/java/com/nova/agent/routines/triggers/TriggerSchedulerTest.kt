package com.nova.agent.routines.triggers

import com.nova.agent.core.EventLog
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Arming, re-arming and firing time triggers, with the alarm, the saved state and the notifier
 * faked. A "reboot" is a new scheduler over the same saved state (alarms don't survive a reboot).
 */
class TriggerSchedulerTest {
    private var zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private var now = millis(2026, 12, 21, 6, 0) // Mon
    private var routines = mutableListOf<Routine>()
    private val fired = mutableListOf<String>()

    private fun millis(y: Int, m: Int, d: Int, h: Int, min: Int, z: ZoneId = zone) =
        ZonedDateTime.of(LocalDateTime.of(y, m, d, h, min), z).toInstant().toEpochMilli()

    private class FakeAlarm(override var canExact: Boolean = true) : AlarmPort {
        var at: Long? = null
        var exact: Boolean? = null
        override fun set(atMillis: Long, exact: Boolean) { at = atMillis; this.exact = exact }
        override fun cancel() { at = null; exact = null }
    }

    private class FakeState : TriggerStatePort {
        var saved: Map<String, TriggerState> = emptyMap()
        override fun load() = saved
        override fun save(state: Map<String, TriggerState>) { saved = state }
    }

    private val alarm = FakeAlarm()
    private val state = FakeState()

    private fun scheduler(a: FakeAlarm = alarm) =
        TriggerScheduler({ routines.toList() }, a, state, { fired += it.name }, { now }, { zone }, EventLog())

    private val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    private fun morning(h: Int = 7, m: Int = 0, id: String = "r1", name: String = "Good morning") =
        Routine(id, name, listOf(RoutineStep("next_alarm", emptyMap())), RoutineTrigger(TriggerEvent.Weekly(LocalTime.of(h, m), weekdays)))

    @Test fun `saving a trigger arms the alarm at its next time, exact when allowed`() = runTest {
        routines += morning()
        scheduler().rearm("saved")
        assertEquals(millis(2026, 12, 21, 7, 0), alarm.at)
        assertEquals(true, alarm.exact)
        assertTrue(fired.isEmpty())
    }

    @Test fun `without the exact-alarm permission the alarm is inexact`() = runTest {
        val inexact = FakeAlarm(canExact = false)
        routines += morning()
        scheduler(inexact).rearm("saved")
        assertEquals(false, inexact.exact)
    }

    @Test fun `editing the time moves the alarm, and the earliest routine wins`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        routines[0] = morning(h = 8)
        s.rearm("edited")
        assertEquals(millis(2026, 12, 21, 8, 0), alarm.at)
        routines += morning(h = 6, m = 30, id = "r2", name = "Early")
        s.rearm("saved")
        assertEquals(millis(2026, 12, 21, 6, 30), alarm.at)
    }

    @Test fun `deleting the routine cancels the alarm and forgets its state`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        routines.clear()
        s.rearm("deleted")
        assertNull(alarm.at)
        assertTrue(state.saved.isEmpty())
    }

    @Test fun `removing just the trigger cancels it too`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        routines[0] = routines[0].copy(trigger = null)
        s.rearm("edited")
        assertNull(alarm.at)
    }

    @Test fun `the alarm fires the routine once and arms the next day`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 3_000
        s.rearm("alarm")
        assertEquals(listOf("Good morning"), fired)
        assertEquals(millis(2026, 12, 22, 7, 0), alarm.at)
        now += 5_000
        s.rearm("routines changed")
        assertEquals("no double fire", 1, fired.size)
    }

    @Test fun `after a reboot the alarm is armed again, and a fire missed while off is posted late within the grace`() = runTest {
        routines += morning()
        scheduler().rearm("saved")
        // Phone off from 06:55 to 07:10; the alarm never went off.
        now = millis(2026, 12, 21, 7, 10)
        scheduler(FakeAlarm()).let { s ->
            s.rearm("boot")
            assertEquals(listOf("Good morning"), fired)
        }
    }

    @Test fun `a fire missed by more than the grace is not posted`() = runTest {
        routines += morning()
        scheduler().rearm("saved")
        now = millis(2026, 12, 21, 9, 0)
        val a = FakeAlarm()
        scheduler(a).rearm("boot")
        assertTrue(fired.isEmpty())
        assertEquals(millis(2026, 12, 22, 7, 0), a.at)
    }

    @Test fun `an inexact alarm up to an hour late still fires`() = runTest {
        val inexact = FakeAlarm(canExact = false)
        routines += morning()
        scheduler(inexact).rearm("saved")
        now = millis(2026, 12, 21, 8, 5)
        scheduler(inexact).rearm("alarm")
        assertEquals(listOf("Good morning"), fired)
    }

    @Test fun `editing a trigger just after its time doesn't fire the old time`() = runTest {
        routines += morning(h = 7)
        val s = scheduler()
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 5)
        routines[0] = morning(h = 7, m = 1) // 07:01 is already past: it's tomorrow's now
        s.rearm("edited")
        assertTrue(fired.isEmpty())
        assertEquals(millis(2026, 12, 22, 7, 1), alarm.at)
    }

    @Test fun `a routine saved after its time today doesn't fire until the next day`() = runTest {
        now = millis(2026, 12, 21, 7, 10)
        routines += morning()
        scheduler().rearm("saved")
        assertTrue(fired.isEmpty())
        assertEquals(millis(2026, 12, 22, 7, 0), alarm.at)
    }

    @Test fun `a once trigger fires once`() = runTest {
        routines += Routine("o", "Leave", listOf(RoutineStep("next_alarm", emptyMap())), RoutineTrigger(TriggerEvent.Once(LocalDate.of(2026, 12, 21), LocalTime.of(18, 30))))
        val s = scheduler()
        s.rearm("saved")
        assertEquals(millis(2026, 12, 21, 18, 30), alarm.at)
        now = millis(2026, 12, 21, 18, 30) + 1_000
        s.rearm("alarm")
        assertEquals(listOf("Leave"), fired)
        assertNull(alarm.at)
        now = millis(2026, 12, 22, 18, 30)
        s.rearm("boot")
        assertEquals(1, fired.size)
    }

    @Test fun `a device time-zone change re-plans in the new zone`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        zone = ZoneId.of("Europe/London")
        s.rearm("time zone")
        assertEquals(millis(2026, 12, 21, 7, 0, ZoneId.of("Europe/London")), alarm.at)
        assertTrue(fired.isEmpty())
    }

    @Test fun `the clock set backwards doesn't leave the trigger stuck in the future`() = runTest {
        routines += morning()
        val s = scheduler()
        now = millis(2026, 12, 22, 6, 0)
        s.rearm("saved")
        now = millis(2026, 12, 21, 6, 0) // TIME_SET back a day
        s.rearm("time set")
        assertEquals(millis(2026, 12, 21, 7, 0), alarm.at)
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(listOf("Good morning"), fired)
    }

    @Test fun `a small clock step backwards doesn't post the same fire twice`() = runTest {
        routines += morning()
        val s = scheduler()
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 5_000
        s.rearm("alarm")
        now = millis(2026, 12, 21, 7, 0) - 10_000 // network time steps the clock back
        s.rearm("time set")
        assertEquals(millis(2026, 12, 22, 7, 0), alarm.at)
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(listOf("Good morning"), fired)
    }

    @Test fun `the next alarm is set before routines are posted`() = runTest {
        routines += morning()
        var armedWhenFired: Long? = null
        val s = TriggerScheduler({ routines.toList() }, alarm, state, { armedWhenFired = alarm.at }, { now }, { zone }, EventLog())
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(millis(2026, 12, 22, 7, 0), armedWhenFired)
    }

    @Test fun `a failing alarm doesn't lose the due posts`() = runTest {
        routines += morning()
        val broken = object : AlarmPort {
            override val canExact = true
            override fun set(atMillis: Long, exact: Boolean) = error("alarm service died")
            override fun cancel() = Unit
        }
        val s = TriggerScheduler({ routines.toList() }, broken, state, { fired += it.name }, { now }, { zone }, EventLog())
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(listOf("Good morning"), fired)
    }

    @Test fun `one failing post doesn't stop the others`() = runTest {
        routines += morning()
        routines += morning(id = "r2", name = "Also")
        val s = TriggerScheduler({ routines.toList() }, alarm, state, {
            if (it.id == "r1") error("boom") else fired += it.name
        }, { now }, { zone }, EventLog())
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(listOf("Also"), fired)
        assertEquals(millis(2026, 12, 22, 7, 0), alarm.at)
    }

    @Test fun `the state is saved before the routine is posted`() = runTest {
        routines += morning()
        var savedWhenFired: Map<String, TriggerState>? = null
        val s = TriggerScheduler({ routines.toList() }, alarm, state, { savedWhenFired = state.saved }, { now }, { zone }, EventLog())
        s.rearm("saved")
        now = millis(2026, 12, 21, 7, 0) + 1_000
        s.rearm("alarm")
        assertEquals(now, savedWhenFired!!["r1"]!!.handledUpTo)
    }

    @Test fun `place triggers are not time triggers`() = runTest {
        routines += Routine("p", "Home", listOf(RoutineStep("next_alarm", emptyMap())), RoutineTrigger(TriggerEvent.Place("home", arriving = true)))
        scheduler().rearm("saved")
        assertNull(alarm.at)
        assertFalse(state.saved.containsKey("p"))
    }

    @Test fun `next fire for the editor`() {
        val r = morning()
        assertEquals(millis(2026, 12, 21, 7, 0), TriggerScheduler.nextFire(r, now, zone))
        assertNull(TriggerScheduler.nextFire(r.copy(trigger = null), now, zone))
    }
}
