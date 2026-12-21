package com.nova.agent.routines

import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolSchema
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A step that would stop to ask the user (or can't run as it is) is refused when the routine is
 * saved, by planning each step with the real tool. Planning never acts.
 */
class RoutinePlanCheckTest {
    private val acted = mutableListOf<String>()

    private inner class Fake(override val name: String, private val plan: (ToolInput) -> ToolPlan) : NovaTool {
        override val tier = ActionTier.SAFE
        override val definition = ToolSchema.tool(name, "fake")
        override suspend fun plan(input: ToolInput): ToolPlan = plan.invoke(input)
    }

    private fun action(name: String) = ToolPlan.Action(ActionRequest(name, ActionTier.SAFE, "do $name"), null) {
        acted += name
        ToolOutcome("done")
    }

    private val tools = mapOf(
        "next_alarm" to Fake("next_alarm") { action("next_alarm") },
        "send_whatsapp" to Fake("send_whatsapp") { input ->
            if (input.string("which_number") == null) {
                ToolPlan.Answer(ToolOutcome("Shruti Rao has several numbers: Mobile 1, Mobile 2. Ask the user which one, then call this tool again.", isError = true))
            } else action("send_whatsapp")
        },
        "call_contact" to Fake("call_contact") {
            ToolPlan.Answer(ToolOutcome("Several contacts are all named 'Shruti Rao', so Nova can't tell them apart. Tell the user to rename one.", isError = true))
        },
        "play_music" to Fake("play_music") { ToolPlan.AskUser("Which song?") },
        "open_app" to Fake("open_app") { throw IllegalStateException("boom") },
    )

    private suspend fun check(vararg steps: RoutineStep) = RoutinePlanCheck.problems(Routine("r", "Test", steps.toList()), tools::get)

    @Test fun `steps that plan an action pass and nothing runs`() = runTest {
        assertEquals(emptyList<RoutineRules.Problem>(), check(RoutineStep("next_alarm", emptyMap()), RoutineStep("send_whatsapp", mapOf("which_number" to "Mobile 2"))))
        assertTrue("planning must never act", acted.isEmpty())
    }

    @Test fun `a step whose tool would answer instead of act is refused with its first sentence`() = runTest {
        val p = check(RoutineStep("next_alarm", emptyMap()), RoutineStep("send_whatsapp", emptyMap())).single()
        assertEquals(1, p.step)
        assertTrue(p.message, p.message.contains("Shruti Rao has several numbers: Mobile 1, Mobile 2."))
        assertTrue("Claude-facing instructions are cut", !p.message.contains("call this tool"))
    }

    @Test fun `namesakes, questions and errors are refused`() = runTest {
        val p = check(RoutineStep("call_contact", emptyMap()), RoutineStep("play_music", emptyMap()), RoutineStep("open_app", emptyMap()))
        assertEquals(listOf(0, 1, 2), p.map { it.step })
        assertTrue(p[0].message, p[0].message.contains("Several contacts are all named"))
        assertEquals(RoutinePlanCheck.WOULD_ASK, p[1].message)
        assertEquals(RoutinePlanCheck.COULD_NOT_CHECK, p[2].message)
    }

    @Test fun `steps whose tool is unknown are left to RoutineRules`() = runTest {
        assertEquals(emptyList<RoutineRules.Problem>(), check(RoutineStep("made_up", emptyMap())))
    }
}
