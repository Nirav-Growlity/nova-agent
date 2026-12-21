package com.nova.agent.routines.triggers

import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import java.time.DayOfWeek
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a fired trigger does: by default only a "tap to run" notification. */
class TriggerFireTest {
    private val trigger = RoutineTrigger(TriggerEvent.Weekly(LocalTime.of(7, 0), setOf(DayOfWeek.MONDAY)))
    private fun routine(vararg tools: String, optIn: Boolean = false) =
        Routine("r", "Good morning", tools.map { RoutineStep(it, emptyMap()) }, trigger.copy(runSafeSteps = optIn))

    private val awake = TriggerFire.Phone(locked = false, screenOn = true, quietHours = false, idle = true)

    @Test fun `by default a trigger only posts a notification`() {
        assertEquals(TriggerFire.Action.Notify(silent = false), TriggerFire.decide(routine("next_alarm"), awake))
        assertEquals(TriggerFire.Action.Notify(silent = false), TriggerFire.decide(routine("send_sms"), awake))
    }

    @Test fun `with the opt-in, simple steps run on an unlocked, idle phone outside quiet hours`() {
        assertEquals(TriggerFire.Action.RunSimpleSteps, TriggerFire.decide(routine("next_alarm", "media_control", optIn = true), awake))
    }

    @Test fun `the opt-in is refused while locked, with the screen off, in quiet hours or while Nova is busy`() {
        val r = routine("next_alarm", optIn = true)
        assertEquals(TriggerFire.Action.Notify(silent = false), TriggerFire.decide(r, awake.copy(locked = true)))
        assertEquals(TriggerFire.Action.Notify(silent = false), TriggerFire.decide(r, awake.copy(screenOn = false)))
        assertEquals(TriggerFire.Action.Notify(silent = true), TriggerFire.decide(r, awake.copy(quietHours = true)))
        assertEquals(TriggerFire.Action.Notify(silent = false), TriggerFire.decide(r, awake.copy(idle = false)))
    }

    @Test fun `the opt-in never covers a step that isn't simple, even if it was stored`() {
        for (tool in listOf("send_sms", "call_contact", "play_music", "set_alarm", "open_app", "start_navigation", "use_app", "read_notifications", "send_whatsapp", "set_timer")) {
            assertEquals(tool, TriggerFire.Action.Notify(silent = false), TriggerFire.decide(routine("next_alarm", tool, optIn = true), awake))
        }
    }

    @Test fun `the ready notification is silent in quiet hours`() {
        assertEquals(TriggerFire.Action.Notify(silent = true), TriggerFire.decide(routine("send_sms"), awake.copy(quietHours = true)))
    }

    @Test fun `only next alarm and media control count as simple`() {
        assertEquals(setOf("next_alarm", "media_control"), TriggerFire.SIMPLE_STEPS)
        assertTrue(TriggerFire.canRunAlone(listOf(RoutineStep("next_alarm", emptyMap()))))
        assertFalse(TriggerFire.canRunAlone(emptyList()))
    }

    @Test fun `notification text`() {
        assertEquals("Good morning is ready. Tap to run.", TriggerFire.readyText("Good morning"))
        assertEquals("A routine is ready", TriggerFire.PUBLIC_TITLE)
    }
}

class ReadyTokensTest {
    private class MapStore : ReadyTokens.Store {
        val map = HashMap<String, String>()
        override fun all(): Map<String, String> = HashMap(map)
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private var now = 1_000_000L
    private val store = MapStore()
    private val tokens = ReadyTokens(store) { now }

    @Test fun `a token runs its routine once`() {
        val t = tokens.issue("r1")
        assertEquals("r1", tokens.claim(t))
        assertNull("tapped again, from history or after a recreate", tokens.claim(t))
    }

    @Test fun `a token expires after two hours, and unknown tokens never run`() {
        val t = tokens.issue("r1")
        now += ReadyTokens.EXPIRY_MS + 1
        assertNull(tokens.claim(t))
        assertNull(tokens.claim("made-up"))
    }

    @Test fun `tokens survive the process being killed, and old ones are cleaned up`() {
        val t = tokens.issue("r1")
        assertEquals("r1", ReadyTokens(store) { now }.claim(t))
        tokens.issue("r2")
        now += ReadyTokens.EXPIRY_MS + 1
        tokens.issue("r3")
        assertEquals(1, store.map.size)
    }

    @Test fun `tokens are long and random`() {
        val a = tokens.issue("r1")
        val b = tokens.issue("r1")
        assertTrue(a.length >= 32)
        assertTrue(a != b)
    }
}
