package com.nova.agent.reminders

import com.nova.agent.core.EventLog
import com.nova.agent.routines.triggers.AlarmPort
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where reminders are kept ([ReminderStore] in the app, a list in tests). */
interface ReminderPort {
    /** Waits for the first load. Null when the file is there but can't be read right now. */
    suspend fun load(): List<Reminder>?
    suspend fun remove(ids: Set<String>)
}

/**
 * Keeps one alarm (its own, apart from the routine triggers') at the next reminder, and shows every
 * reminder that is due whenever it runs: the alarm, app start, boot, app update, clock and time-zone
 * changes, and every change to the list.
 *
 * A reminder must not get lost, which shapes the order:
 * - However late it is (the phone was off), it is still shown, with the time it was due.
 * - It is shown first and removed after. If Nova dies in between it is shown again, in the same
 *   notification. If it can't be shown (notifications off), it stays for the next run.
 * - The alarm is only ever set for a time still to come, so one that can't be shown or removed can't
 *   make it ring over and over; [shown] keeps it from being posted twice meanwhile.
 * - When the file can't be read, the alarm that is already set is left alone.
 */
class ReminderScheduler(
    private val port: ReminderPort,
    private val alarm: AlarmPort,
    /** Shows it; false when the user wouldn't see it. The flag is true when it is over a minute late. */
    private val show: (Reminder, late: Boolean) -> Boolean,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
    private val log: EventLog,
) {
    private val lock = Mutex()
    private val shown = mutableSetOf<String>()

    /** True when the next reminder's alarm is set, or there is nothing to set. */
    suspend fun rearm(reason: String): Boolean = lock.withLock {
        val all = port.load() ?: run {
            log.error("REMINDER list unreadable, alarm left as it was ($reason)")
            return@withLock false
        }
        val now = clock()
        val z = zone()
        val (due, ahead) = all.filterNot { it.id in shown }.partition { Reminders.millis(it, z) <= now }

        val armed = try {
            val next = ahead.minOfOrNull { Reminders.millis(it, z) }
            if (next == null) alarm.cancel() else alarm.set(next, alarm.canExact)
            log.info("REMINDER ${ahead.size} to come${if (next != null && !alarm.canExact) ", inexact alarm" else ""} ($reason)")
            true
        } catch (e: Exception) {
            log.error("REMINDER couldn't set the alarm (${e.javaClass.simpleName})")
            false
        }

        for (r in due) {
            val ok = runCatching { show(r, now - Reminders.millis(r, z) > LATE_MS) }.getOrDefault(false)
            if (ok) shown += r.id else log.error("REMINDER is due but can't be shown: are Nova's notifications off?")
        }
        val done = all.map { it.id }.filter { it in shown }.toSet()
        if (done.isNotEmpty()) {
            try {
                port.remove(done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("REMINDER shown but not removed yet (${e.javaClass.simpleName})")
            }
        }
        armed
    }

    private companion object { const val LATE_MS = 60_000L }
}
