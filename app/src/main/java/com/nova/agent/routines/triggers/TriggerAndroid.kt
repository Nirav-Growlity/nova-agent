package com.nova.agent.routines.triggers

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.nova.agent.core.EventLog

/**
 * One AlarmManager alarm: the time triggers', or with another [action] the reminders'. Exact (setExactAndAllowWhileIdle) when the user
 * allowed alarms and reminders, otherwise inexact (setAndAllowWhileIdle, which Android may deliver
 * up to about an hour late); Settings → Routines says which. The PendingIntent is explicit and
 * immutable, and targets the non-exported [TriggerReceiver].
 */
class AndroidAlarm(
    private val context: Context,
    private val log: EventLog,
    /** Also what keeps the two alarms apart: PendingIntents with different actions are different. */
    private val action: String = TriggerReceiver.ACTION_ALARM,
) : AlarmPort {
    private val manager = context.getSystemService(AlarmManager::class.java)

    override val canExact: Boolean get() = manager.canScheduleExactAlarms()

    override fun set(atMillis: Long, exact: Boolean) {
        val pending = pending()
        if (exact) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
                return
            } catch (_: SecurityException) {
                // Revoked between the check and the call: fall through to inexact.
                log.info("TRIGGER exact alarm refused, using inexact")
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
    }

    override fun cancel() = manager.cancel(pending())

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, TriggerReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/**
 * Trigger bookkeeping in SharedPreferences: per routine, a hash of its trigger and the time handled
 * up to (no names, times of day or places), and the one-time "tap to run" tokens.
 */
class TriggerPrefs(context: Context) : TriggerStatePort, ReadyTokens.Store {
    private val state = context.getSharedPreferences("nova_trigger_state", Context.MODE_PRIVATE)
    private val tokens = context.getSharedPreferences("nova_ready_tokens", Context.MODE_PRIVATE)

    override fun load(): Map<String, TriggerState> = state.all.mapNotNull { (id, v) ->
        val s = v as? String ?: return@mapNotNull null
        val handled = s.substringAfter('|', "").toLongOrNull() ?: return@mapNotNull null
        id to TriggerState(s.substringBefore('|'), handled)
    }.toMap()

    override fun save(state: Map<String, TriggerState>) {
        // commit, not apply: the alarm's process can be killed right after the fire is posted.
        this.state.edit().clear().apply {
            state.forEach { (id, s) -> putString(id, "${s.signature}|${s.handledUpTo}") }
        }.commit()
    }

    override fun all(): Map<String, String> = tokens.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
    override fun put(key: String, value: String) { tokens.edit().putString(key, value).commit() }
    override fun remove(key: String) { tokens.edit().remove(key).commit() }
}
