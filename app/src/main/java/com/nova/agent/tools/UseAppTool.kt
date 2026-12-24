package com.nova.agent.tools

import com.nova.agent.apps.AppMatchResult
import com.nova.agent.apps.AppMatcher
import com.nova.agent.apps.InstalledApps
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.screen.Playbooks
import com.nova.agent.screen.ScreenAgent

/**
 * Does something inside any app by driving its screen (M5). The task runs in [ScreenAgent], a
 * separate loop with its own step and time limits, where every tap and type is checked by
 * ActionPolicy. This call itself is checked too: payment apps are refused up front, and since
 * Nova reads the screen (personal content), a doubtful voice can't start it and Phone-mode voice
 * needs a yes, except for apps with nothing personal to read out (shopping, food, rides, video, maps).
 */
class UseAppTool(
    private val apps: InstalledApps,
    private val screenAgent: ScreenAgent,
) : NovaTool {
    override val name = "use_app"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Do something inside an app by reading and operating its screen: search, open a chat, change a setting, " +
            "add to cart, read what an app shows. It opens the app first and does the whole task by itself. The phone " +
            "asks the user before anything that sends, posts, deletes, books or changes settings, so don't ask first. " +
            "It never pays. Prefer the dedicated tools when they fit (calls, SMS, WhatsApp text, navigation, music, alarms).",
        ToolSchema.string("app_name", "App as the user said it, e.g. 'settings', 'swiggy'. Empty string for the app already on screen."),
        ToolSchema.string(
            "task",
            "What to do, specific and complete, in the user's words where possible, e.g. 'search for paneer " +
                "pizza and add the first one to the cart'. Put everything into one task (all the items of a list, " +
                "with brand, size and quantity where the user gave them). Include exact message text if there is any."
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val task = input.string("task") ?: return ToolPlan.Answer(ToolOutcome("task is empty; ask the user what to do", isError = true))
        val query = input.string("app_name")
        val app = if (query.isNullOrBlank()) null else when (val match = AppMatcher.match(query, apps.list())) {
            is AppMatchResult.Unique -> match.match.app
            is AppMatchResult.Ambiguous -> return ToolPlan.Answer(
                ToolOutcome(
                    "Several installed apps match '$query': ${match.candidates.joinToString(", ") { it.app.label }}. " +
                        "Ask the user which one (ask_user), then call use_app with the exact name."
                )
            )
            is AppMatchResult.NotFound -> return ToolPlan.Answer(
                ToolOutcome("No installed app matches '$query'. Tell the user.", isError = true)
            )
        }
        val request = ActionRequest(
            toolName = name,
            declaredTier = tier,
            summary = "use ${app?.label ?: "the app on screen"} to $task",
            targetPackage = app?.packageName,
            targetAppLabel = app?.label,
            readsPersonalContent = true,
            asksBeforeReadingAloud = !Playbooks.nothingPersonal(app?.packageName),
        )
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) { scope ->
            screenAgent.run(app, task, scope)
        }
    }
}
