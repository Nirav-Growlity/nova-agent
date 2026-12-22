package com.nova.agent.routines.triggers

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nova.agent.graph
import kotlinx.coroutines.launch

/**
 * Re-arms reminders and time triggers (and shows or fires the due ones) on their alarms, after a reboot or an app
 * update (both clear alarms; place triggers are re-added then too), when the time or time zone changes, and when the user grants or
 * revokes "Alarms & reminders". Not exported: only the system and Nova's own alarm reach it, and
 * any other action is ignored.
 */
class TriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reason = REASONS[intent.action] ?: return
        val pending = goAsync()
        val graph = context.graph
        graph.scope.launch {
            try {
                // Reminders before routines: a routine that runs on its own can take a while.
                graph.rearmReminders(reason)
                if (intent.action == ACTION_REMINDER) return@launch
                // Time first (quick and due now), then places, which may wait for a fix. Both finish
                // before the broadcast does, so Android doesn't kill the process half-way.
                try {
                    graph.triggers.rearm(reason)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    graph.log.error("TRIGGER re-arm failed (${e.javaClass.simpleName})")
                }
                graph.rearmPlacesNow(reason, force = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ALARM = "com.nova.agent.action.TRIGGER_ALARM"
        const val ACTION_REMINDER = "com.nova.agent.action.REMINDER_ALARM"

        private val REASONS = mapOf(
            ACTION_ALARM to "alarm",
            ACTION_REMINDER to "reminder alarm",
            Intent.ACTION_BOOT_COMPLETED to "boot",
            Intent.ACTION_MY_PACKAGE_REPLACED to "app update",
            Intent.ACTION_TIMEZONE_CHANGED to "time zone change",
            Intent.ACTION_TIME_CHANGED to "clock change",
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED to "exact alarm permission",
        )
    }
}
