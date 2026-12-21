package com.nova.agent.tools

import android.app.AlarmManager
import android.content.Context
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Says when the next alarm rings (AlarmManager only knows the next one). SAFE. */
class NextAlarmTool(private val context: Context) : NovaTool {
    override val name = "next_alarm"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Find out when the user's next alarm will ring (from any clock app). Use for 'what alarms do I have', 'when is my alarm'.",
    )

    override suspend fun plan(input: ToolInput): ToolPlan =
        ToolPlan.Action(ActionRequest(name, tier, "check your next alarm"), cancelWindowAnnouncement = null) {
            val next = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime
            NextAlarmText.describe(next, System.currentTimeMillis(), ZoneId.systemDefault()).let { ToolOutcome(it, userSummary = it) }
        }
}

/** Pure, unit-tested. */
object NextAlarmText {
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun describe(triggerMillis: Long?, nowMillis: Long, zone: ZoneId): String {
        if (triggerMillis == null) return "No alarm is set."
        val at = Instant.ofEpochMilli(triggerMillis).atZone(zone)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val time = ClockText.time(at.hour, at.minute)
        val day = when (ChronoUnit.DAYS.between(today, at.toLocalDate())) {
            0L -> "today"
            1L -> "tomorrow"
            else -> DAY.format(at)
        }
        return "The next alarm rings $day at $time."
    }
}
