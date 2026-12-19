package com.nova.agent.tools

import android.content.Intent
import android.provider.AlarmClock
import java.util.Locale
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Alarm in the clock app, set without opening its UI. SAFE. */
class SetAlarmTool(private val launcher: ActivityLauncher) : NovaTool {
    override val name = "set_alarm"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Set an alarm in the phone's clock app for the next time the clock shows hour:minute. Work out " +
            "the 24-hour time from what the user said and the current time.",
        ToolSchema.integer("hour", "Hour, 0-23 (24-hour clock)."),
        ToolSchema.integer("minute", "Minute, 0-59."),
        ToolSchema.string("label", "Short label if the user gave one, otherwise an empty string."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val hour = input.int("hour")?.takeIf { it in 0..23 }
            ?: return invalid("hour must be 0-23")
        val minute = input.int("minute")?.takeIf { it in 0..59 }
            ?: return invalid("minute must be 0-59")
        val label = input.string("label")
        val time = ClockText.time(hour, minute)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        return ToolPlan.Action(ActionRequest(name, tier, "set an alarm for $time"), cancelWindowAnnouncement = null) {
            val result = launcher.launch(intent, "Clock")
            ToolOutcome(result.describeFor("Alarm for $time"), isError = !result.started && !result.needsUserTap)
        }
    }
}

/** Countdown timer in the clock app, started without opening its UI. SAFE. */
class SetTimerTool(private val launcher: ActivityLauncher) : NovaTool {
    override val name = "set_timer"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Start a countdown timer in the phone's clock app.",
        ToolSchema.integer("seconds", "Timer length in seconds, 1-86400 (e.g. 600 for ten minutes)."),
        ToolSchema.string("label", "Short label if the user gave one, otherwise an empty string."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val seconds = input.int("seconds")?.takeIf { it in 1..MAX_SECONDS }
            ?: return invalid("seconds must be 1-$MAX_SECONDS")
        val label = input.string("label")
        val length = ClockText.duration(seconds)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) } }
        return ToolPlan.Action(ActionRequest(name, tier, "start a timer for $length"), cancelWindowAnnouncement = null) {
            val result = launcher.launch(intent, "Clock")
            ToolOutcome(result.describeFor("$length timer"), isError = !result.started && !result.needsUserTap)
        }
    }

    private companion object { const val MAX_SECONDS = 24 * 60 * 60 }
}

private fun invalid(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))

/** How alarms and timers are said back. Pure, unit-tested. */
object ClockText {
    fun time(hour: Int, minute: Int): String {
        val h12 = if (hour % 12 == 0) 12 else hour % 12
        val suffix = if (hour < 12) "AM" else "PM"
        return String.format(Locale.ROOT, "%d:%02d %s", h12, minute, suffix)
    }

    fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { plural(it, "hour") },
            m.takeIf { it > 0 }?.let { plural(it, "minute") },
            s.takeIf { it > 0 }?.let { plural(it, "second") },
        ).joinToString(" ")
    }

    private fun plural(n: Int, unit: String) = if (n == 1) "1 $unit" else "$n ${unit}s"
}
