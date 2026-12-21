package com.nova.agent.tools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.nova.agent.context.CorrectionKind
import com.nova.agent.context.CorrectionStore
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.PlacesSource
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/**
 * Turn-by-turn navigation in Google Maps via the google.navigation: intent. A destination that
 * clearly names a saved place ("hoem", or a learned correction) goes to that place's address.
 */
class StartNavigationTool(
    private val context: Context,
    private val launcher: ActivityLauncher,
    private val places: PlacesSource,
    private val corrections: CorrectionStore,
) : NovaTool {
    override val name = "start_navigation"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Start turn-by-turn navigation in Google Maps on the user's phone. Only call this when the " +
            "destination is specific enough to identify one place (a saved place's address, a unique " +
            "landmark, or a business plus area/city). If several different places could match, call " +
            "ask_user first instead of guessing.",
        ToolSchema.string(
            "destination",
            "Destination as Google Maps would search it, e.g. 'Phoenix Marketcity, Whitefield, Bengaluru' " +
                "or a saved place's full address. Never a vague phrase like 'the mall'."
        ),
        ToolSchema.enum(
            "travel_mode",
            "How the user is travelling. Use driving unless they said otherwise.",
            listOf("driving", "two_wheeler", "walking", "bicycling"),
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val asked = input.string("destination")
            ?: return ToolPlan.Answer(ToolOutcome("destination is empty; ask the user where to go", isError = true))
        val saved = savedPlace(asked)
        val destination = saved?.address ?: asked
        val spoken = saved?.name ?: asked
        val mode = when (input.string("travel_mode")) {
            "two_wheeler" -> "l"
            "walking" -> "w"
            "bicycling" -> "b"
            else -> "d"
        }
        val mapsInstalled = isInstalled(MAPS_PACKAGE)
        val intent = if (mapsInstalled) {
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}&mode=$mode"))
                .setPackage(MAPS_PACKAGE)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}"))
        }
        val request = ActionRequest(
            toolName = name,
            declaredTier = tier,
            summary = "start navigation to $spoken",
            targetPackage = if (mapsInstalled) MAPS_PACKAGE else null,
            targetAppLabel = "Google Maps",
        )
        return ToolPlan.Action(request, cancelWindowAnnouncement = "Navigating to $spoken.") {
            val result = launcher.launch(intent, "Google Maps")
            ToolOutcome(result.describeFor("Navigation to $spoken"), isError = !result.started && !result.needsUserTap)
        }
    }

    private suspend fun savedPlace(destination: String) =
        (NameMatcher.match(destination, places.places(), { it.name }, corrections.aliases(CorrectionKind.PLACE))
            as? NameMatch.Unique)?.match?.item

    private fun isInstalled(pkg: String) = runCatching {
        context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)); true
    }.getOrDefault(false)

    private companion object { const val MAPS_PACKAGE = "com.google.android.apps.maps" }
}
