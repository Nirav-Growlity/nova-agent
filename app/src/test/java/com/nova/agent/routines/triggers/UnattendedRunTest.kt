package com.nova.agent.routines.triggers

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.InputChannel
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineRunner
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.tools.ToolSchema
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A routine's steps run on the trigger alone (the per-routine opt-in) through the real
 * ActionExecutor and ActionPolicy. Even if the opt-in were somehow set on a routine with other
 * steps, nothing but a plain SAFE step runs, and nobody is ever asked.
 */
class UnattendedRunTest {
    private val ran = mutableListOf<String>()

    private inner class Fake(
        override val name: String,
        override val tier: ActionTier = ActionTier.SAFE,
        private val cancelWindow: String? = null,
        private val personal: Boolean = false,
    ) : NovaTool {
        override val definition = ToolSchema.tool(name, "fake")
        override suspend fun plan(input: ToolInput): ToolPlan =
            ToolPlan.Action(ActionRequest(name, tier, "do $name", readsPersonalContent = personal), cancelWindow) {
                ran += name
                ToolOutcome("$name done", userSummary = if (name == "next_alarm") "The next alarm rings tomorrow at 6:30 AM." else null)
            }
    }

    private val executor = ActionExecutor(
        ToolRegistry(listOf(
            Fake("next_alarm"), Fake("media_control"), Fake("send_sms", ActionTier.SENSITIVE), Fake("call_contact", ActionTier.SENSITIVE),
            Fake("start_navigation", cancelWindow = "Navigating home."), Fake("read_notifications", personal = true),
        )),
        ActionPolicy(), { locked }, EventLog(), ConversationStore(),
    )
    private var locked = false
    private var quiet = false
    private val run = UnattendedRun(executor, RoutineRunner(EventLog())) {
        PolicyContext(InputChannel.CHAT, AudioMode.EARPHONE, deviceLocked = locked, speakerConfidence = 0f, quietHours = quiet, unattended = true)
    }

    private fun routine(vararg tools: String) = Routine(
        "r", "Good morning", tools.map { RoutineStep(it, emptyMap()) },
        RoutineTrigger(TriggerEvent.Weekly(LocalTime.of(7, 0), setOf(DayOfWeek.MONDAY)), runSafeSteps = true),
    )

    @Test fun `simple steps run on the trigger alone`() = runTest {
        val result = run.run(routine("next_alarm", "media_control"))
        assertEquals(listOf("next_alarm", "media_control"), ran)
        assertTrue(result.allDone)
        assertTrue(result.summary, result.summary.contains("The next alarm rings tomorrow at 6:30 AM."))
    }

    @Test fun `a SENSITIVE step never runs without the user, and the rest stop`() = runTest {
        val result = run.run(routine("send_sms", "call_contact", "next_alarm"))
        assertTrue("nothing sent, nothing called: $ran", "send_sms" !in ran && "call_contact" !in ran)
        assertFalse(result.allDone)
    }

    @Test fun `a step with a cancel window the user can't see is refused`() = runTest {
        val result = run.run(routine("next_alarm", "start_navigation"))
        assertEquals(listOf("next_alarm"), ran)
        assertFalse(result.allDone)
    }

    @Test fun `personal content is never read out on a trigger`() = runTest {
        run.run(routine("read_notifications"))
        assertTrue(ran.isEmpty())
    }

    @Test fun `locked or in quiet hours, even simple steps don't run`() = runTest {
        locked = true
        assertFalse(run.run(routine("next_alarm")).allDone)
        locked = false
        quiet = true
        assertFalse(run.run(routine("next_alarm")).allDone)
        assertTrue(ran.isEmpty())
    }
}
