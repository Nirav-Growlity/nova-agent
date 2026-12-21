package com.nova.agent.routines.triggers

import com.nova.agent.context.SavedPlace
import com.nova.agent.core.EventLog
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins, the arrive/leave gate and fence (re)arming, with LocationManager faked. */
class PlaceTriggersTest {
    // ------------------------------------------------------------------ pins

    private val home = SavedPlace("home", "12 MG Road, Bengaluru")
    private val pin = PlacePins.pin(home, 12.9716, 77.5946)

    @Test fun `a pin is kept only while its place is remembered with the same address`() {
        assertEquals(listOf(pin), PlacePins.prune(listOf(pin), listOf(home)))
        assertTrue(PlacePins.prune(listOf(pin), listOf(home.copy(address = "4 Brigade Road"))).isEmpty())
        assertTrue(PlacePins.prune(listOf(pin), emptyList()).isEmpty())
        assertEquals(listOf(pin), PlacePins.prune(listOf(pin), listOf(SavedPlace("My Home", home.address))))
    }

    @Test fun `pins round-trip and bad lines are dropped`() {
        val text = PlacePins.encode(listOf(pin)) + "\ngarbage\nx\t1\t2"
        assertEquals(listOf(pin), PlacePins.decode(text))
    }

    @Test fun `the pin file holds a hash of the address, not the address`() {
        assertFalse(PlacePins.encode(listOf(pin)).contains("MG Road"))
    }

    // ------------------------------------------------------------------ gate

    @Test fun `armed inside, the first entering is ignored, then leaving fires a leave trigger`() {
        var s = PlaceGate.armed("sig", inside = true, lastFire = 0)
        val (f1, s1) = PlaceGate.event(s, arriving = false, entering = true, now = 1_000); s = s1
        assertFalse(f1)
        val (f2, _) = PlaceGate.event(s, arriving = false, entering = false, now = 2_000)
        assertTrue(f2)
    }

    @Test fun `armed outside, the first exit is ignored and an arrival fires`() {
        var s = PlaceGate.armed("sig", inside = false, lastFire = 0)
        val (f1, s1) = PlaceGate.event(s, arriving = true, entering = false, now = 1_000); s = s1
        assertFalse(f1)
        assertTrue(PlaceGate.event(s, arriving = true, entering = true, now = 2_000).first)
    }

    @Test fun `armed with no fix, the first entering is ignored (it may be the arm-time report)`() {
        var s = PlaceGate.armed("sig", inside = null, lastFire = 0)
        val (f1, s1) = PlaceGate.event(s, arriving = true, entering = true, now = 1_000); s = s1
        assertFalse(f1)
        val (_, s2) = PlaceGate.event(s, arriving = true, entering = false, now = 2_000); s = s2
        assertTrue(PlaceGate.event(s, arriving = true, entering = true, now = 3_000).first)
    }

    @Test fun `GPS jitter at the edge fires at most once in 30 minutes`() {
        var s = PlaceGate.armed("sig", inside = false, lastFire = 0)
        val t0 = 10 * 60 * 60_000L
        val (a, s1) = PlaceGate.event(s, arriving = true, entering = true, now = t0); s = s1
        val (_, s2) = PlaceGate.event(s, arriving = true, entering = false, now = t0 + 60_000); s = s2
        val (b, s3) = PlaceGate.event(s, arriving = true, entering = true, now = t0 + 120_000); s = s3
        val (c, _) = PlaceGate.event(s, arriving = true, entering = true, now = t0 + PlaceGate.DEBOUNCE_MS + 1)
        assertTrue(a); assertFalse(b); assertTrue(c)
    }

    // ------------------------------------------------------------------ scheduler

    private class FakeFences : FencePort {
        val registered = mutableMapOf<String, Triple<Double, Double, Float>>()
        var adds = 0
        override fun isRegistered(routineId: String) = routineId in registered
        override fun add(routineId: String, lat: Double, lon: Double, radiusM: Float) { adds++; registered[routineId] = Triple(lat, lon, radiusM) }
        override fun remove(routineId: String) { registered.remove(routineId) }
    }

    private class FakeState : FenceStatePort {
        var saved: Map<String, FenceState> = emptyMap()
        override fun load() = saved
        override fun save(state: Map<String, FenceState>) { saved = state }
    }

    private val fences = FakeFences()
    private val state = FakeState()
    private var routines = mutableListOf<Routine>()
    private var places = listOf(home)
    private var pins = listOf(pin)
    private var allowed = true
    private var known = true
    private var inside: Boolean? = false
    private var now = 10 * 60 * 60_000L
    private val fired = mutableListOf<String>()
    private val log = EventLog()

    private val scheduler = FenceScheduler(
        routines = { routines.toList() }, places = { places }, pins = { pins }, placesKnown = { known },
        port = fences, state = state, allowed = { allowed }, insideNow = { _, _, _ -> inside },
        fire = { fired += it.name }, clock = { now }, log = log,
    )

    private fun arrive(id: String = "r1", place: String = "home", arriving: Boolean = true) =
        Routine(id, "Home time", listOf(RoutineStep("next_alarm", emptyMap())), RoutineTrigger(TriggerEvent.Place(place, arriving)))

    @Test fun `a place trigger registers one fence at the pin, and nothing else does`() = runTest {
        routines += arrive()
        routines += Routine("t", "Timer", listOf(RoutineStep("next_alarm", emptyMap())))
        scheduler.rearm("saved")
        assertEquals(setOf("r1"), fences.registered.keys)
        assertEquals(FenceScheduler.RADIUS_M, fences.registered["r1"]!!.third)
    }

    @Test fun `an unchanged fence isn't touched again, a vanished one is re-added`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        scheduler.rearm("app start")
        assertEquals(1, fences.adds)
        fences.registered.clear() // reboot
        scheduler.rearm("boot")
        assertEquals(2, fences.adds)
    }

    @Test fun `deleting the routine, forgetting the place or losing the pin removes the fence`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        pins = emptyList()
        scheduler.rearm("pin removed")
        assertTrue(fences.registered.isEmpty())
        pins = listOf(pin); scheduler.rearm("pinned"); assertEquals(1, fences.registered.size)
        places = listOf(home.copy(address = "somewhere else"))
        scheduler.rearm("address changed")
        assertTrue(fences.registered.isEmpty())
        places = listOf(home); scheduler.rearm("x"); routines.clear(); scheduler.rearm("deleted")
        assertTrue(fences.registered.isEmpty())
        assertTrue(state.saved.isEmpty())
    }

    @Test fun `without location permission no fence is registered`() = runTest {
        routines += arrive()
        allowed = false
        scheduler.rearm("saved")
        assertTrue(fences.registered.isEmpty())
    }

    @Test fun `arriving fires an arrival trigger only, after the arm-time exit is ignored`() = runTest {
        routines += arrive()
        routines += arrive(id = "r2", arriving = false)
        inside = false
        scheduler.rearm("saved")
        scheduler.onEvent("r1", entering = false)
        scheduler.onEvent("r2", entering = false) // the initial "outside" report
        assertTrue(fired.isEmpty())
        scheduler.onEvent("r1", entering = true)
        scheduler.onEvent("r2", entering = true)
        assertEquals(listOf("Home time"), fired)
    }

    @Test fun `an event for a deleted routine or an unknown id does nothing`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        routines.clear()
        scheduler.onEvent("r1", entering = true)
        scheduler.onEvent("nope", entering = true)
        assertTrue(fired.isEmpty())
    }

    @Test fun `coordinates never reach the log`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        scheduler.onEvent("r1", entering = true)
        val text = log.events.value.joinToString("\n") { it.toString() }
        assertFalse(text.contains("12.97"))
        assertFalse(text.contains("77.59"))
    }

    @Test fun `the saved fence state holds hashes and times only`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        val s = state.saved["r1"]!!
        assertFalse(s.signature.contains("12.97"))
        assertNull(s.toString().let { if (it.contains("MG Road")) it else null })
    }

    @Test fun `the fence signature uses the pin's random token, not its coordinates`() = runTest {
        val a = PlacePins.pin(home, 12.9716, 77.5946)
        val b = PlacePins.pin(home, 12.9716, 77.5946)
        assertTrue(a.token != b.token)
        routines += arrive()
        pins = listOf(a); scheduler.rearm("a"); val sigA = state.saved["r1"]!!.signature
        pins = listOf(b); scheduler.rearm("b"); val sigB = state.saved["r1"]!!.signature
        assertTrue(sigA != sigB)
        assertEquals(2, fences.adds) // a pin set again is a new fence
    }

    @Test fun `nothing is logged when re-arming changes nothing`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        val before = log.events.value.size
        scheduler.rearm("resume")
        assertEquals(before, log.events.value.size)
    }

    @Test fun `unreadable memory leaves the fences alone`() = runTest {
        routines += arrive()
        scheduler.rearm("saved")
        known = false; places = emptyList()
        scheduler.rearm("memory unreadable")
        assertEquals(1, fences.registered.size)
        assertTrue("r1" in state.saved)
    }
}
