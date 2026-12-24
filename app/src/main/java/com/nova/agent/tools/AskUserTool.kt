package com.nova.agent.tools

import com.nova.agent.policy.ActionTier

/**
 * Lets Claude ask a clarifying question mid-task. Voice, and any app task: Nova speaks it and
 * listens without the wake word. Text: it appears in chat/notification and the next reply answers
 * it. The options are buttons wherever the question shows on screen.
 */
class AskUserTool : NovaTool {
    override val name = "ask_user"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Ask the user a short clarifying question and wait for the answer. Use it when the request is " +
            "ambiguous (several places or apps could match) instead of guessing. Offer at most three options.",
        ToolSchema.string("question", "One short question, e.g. 'Phoenix Marketcity in Whitefield or Phoenix Mall of Asia in Hebbal?'"),
        ToolSchema.strings("options", "The possible answers, at most three, a few words each, e.g. ['Whitefield', 'Hebbal']. Empty for an open question."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan =
        input.string("question")?.let { ToolPlan.AskUser(it, input.strings("options").map { o -> o.take(MAX_OPTION_CHARS) }.distinct().take(MAX_OPTIONS)) }
            ?: ToolPlan.Answer(ToolOutcome("question is empty", isError = true))

    private companion object {
        const val MAX_OPTIONS = 3
        const val MAX_OPTION_CHARS = 60
    }
}
