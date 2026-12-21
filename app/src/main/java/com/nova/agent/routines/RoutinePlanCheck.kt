package com.nova.agent.routines

import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolPlan

/**
 * Plans each step with its real tool, the way it will be planned when the routine runs, without
 * running anything (a plan never acts; only ActionExecutor calls execute). A step whose tool would
 * answer or ask instead of act (a contact with two mobile numbers, two contacts with the same name,
 * a missing permission, a question) can't run inside a routine, where nobody is asked, so it is
 * refused when the routine is saved. Tools are planned directly, not through ActionExecutor, so
 * nothing is logged or added to the conversation. Pure apart from the tools, unit-tested.
 */
object RoutinePlanCheck {
    const val WOULD_ASK = "This step would stop to ask you something, so it can't be in a routine. Make it more specific."
    const val COULD_NOT_CHECK = "Nova couldn't check this step. Try again, or change it."

    suspend fun problems(routine: Routine, tools: (String) -> NovaTool?): List<RoutineRules.Problem> =
        routine.steps.mapIndexedNotNull { i, step ->
            // Unknown tools are RoutineRules' job (the allowlist).
            val tool = tools(step.tool) ?: return@mapIndexedNotNull null
            val plan = try {
                tool.plan(ToolInput(step.args))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                return@mapIndexedNotNull RoutineRules.Problem(i, COULD_NOT_CHECK)
            }
            when (plan) {
                is ToolPlan.Action -> null
                is ToolPlan.AskUser -> RoutineRules.Problem(i, WOULD_ASK)
                is ToolPlan.Answer -> RoutineRules.Problem(i, "This step can't run on its own: ${firstSentence(plan.outcome.text)}")
            }
        }

    /** The tool's answer is written for Claude; its first sentence says what is wrong, the rest how to ask. */
    private fun firstSentence(text: String): String =
        text.trim().split(Regex("(?<=[.!?])\\s+")).first().take(MAX_SENTENCE).replaceFirstChar(Char::uppercase)

    private const val MAX_SENTENCE = 200
}
