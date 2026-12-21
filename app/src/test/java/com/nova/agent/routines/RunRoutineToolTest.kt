package com.nova.agent.routines

import com.nova.agent.core.EventLog
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolPlan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A trigger's "tap to run" and Settings' Run now name the routine by id, never by a name that is
 * matched loosely: if "Good night" was deleted, the tap must not run "Good night music".
 */
class RunRoutineToolTest {
    private val step = listOf(RoutineStep("next_alarm", emptyMap()))
    private var routines = listOf(Routine("a", "Good night", step), Routine("b", "Good night music", step))
    private val tool = RunRoutineTool({ routines }, RoutineRunner(EventLog()))

    private suspend fun planned(input: Map<String, String>) = tool.plan(ToolInput(input))

    @Test fun `by id it runs exactly that routine, with its name as the words to check`() = runTest {
        val plan = planned(mapOf("id" to "a")) as ToolPlan.Action
        assertEquals("Good night", plan.request.requiredUserWords)
        assertEquals("run the routine \"Good night\"", plan.request.summary)
    }

    @Test fun `a deleted routine's id runs nothing, not a routine with a similar name`() = runTest {
        routines = routines.filterNot { it.id == "a" }
        val plan = planned(mapOf("id" to "a"))
        assertTrue(plan is ToolPlan.Answer)
        assertEquals(RunRoutineTool.GONE, (plan as ToolPlan.Answer).outcome.userSummary)
    }

    @Test fun `by name it still prefers the exact name`() = runTest {
        assertEquals("Good night", (planned(mapOf("name" to "good night")) as ToolPlan.Action).request.requiredUserWords)
    }
}
