package com.nova.agent.tools

import com.nova.agent.apps.AppMatchResult
import com.nova.agent.apps.AppMatcher
import com.nova.agent.apps.InstalledApps
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Opens an installed app, fuzzy-matching labels and package names ("insta" -> Instagram). */
class OpenAppTool(
    private val apps: InstalledApps,
    private val launcher: ActivityLauncher,
) : NovaTool {
    override val name = "open_app"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Open an app installed on the user's phone. Pass the name the user said (or your best reading " +
            "of it); the phone fuzzy-matches it against installed apps. If the result lists several " +
            "matches, ask the user which one with ask_user.",
        ToolSchema.string("app_name", "App name as the user said it, e.g. 'insta', 'YouTube Music', 'zepto'."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val query = input.string("app_name")
            ?: return ToolPlan.Answer(ToolOutcome("app_name is empty", isError = true))
        return when (val match = AppMatcher.match(query, apps.list())) {
            is AppMatchResult.Unique -> {
                val app = match.match.app
                val intent = apps.launchIntent(app.packageName)
                    ?: return ToolPlan.Answer(ToolOutcome("${app.label} has no launchable screen", isError = true))
                val request = ActionRequest(
                    toolName = name,
                    declaredTier = tier,
                    summary = "open ${app.label}",
                    targetPackage = app.packageName,
                    targetAppLabel = app.label,
                )
                ToolPlan.Action(request, cancelWindowAnnouncement = null) {
                    ToolOutcome(launcher.launch(intent, app.label).describeFor("Opening ${app.label}"))
                }
            }
            is AppMatchResult.Ambiguous -> ToolPlan.Answer(
                ToolOutcome(
                    "Several installed apps match '$query': " +
                        match.candidates.joinToString(", ") { it.app.label } +
                        ". Ask the user which one they mean (ask_user), then call open_app with the exact name."
                )
            )
            is AppMatchResult.NotFound -> ToolPlan.Answer(
                ToolOutcome(
                    "No installed app matches '$query'." +
                        (if (match.nearest.isNotEmpty()) " Closest: ${match.nearest.joinToString(", ") { it.app.label }}." else "") +
                        " Tell the user, or ask if they meant one of the closest.",
                    isError = true,
                )
            )
        }
    }
}
