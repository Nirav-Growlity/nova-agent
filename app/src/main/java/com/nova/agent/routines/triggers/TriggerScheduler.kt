package com.nova.agent.routines.triggers

import com.nova.agent.core.EventLog
import com.nova.agent.routines.Routine
import com.nova.agent.routines.Routines
import com.nova.agent.routines.TriggerEvent
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The one app alarm (AlarmManager in the app, a fake in tests). */
interface AlarmPort {
    /** SCHEDULE_EXACT_ALARM is granted. Without it the alarm is inexact and can be up to an hour late. */
    val canExact: Boolean
    fun set(atMillis: Long, exact: Boolean)
    fun cancel()
}

/** Per routine: a hash of its time trigger, and the time up to which its fires were handled. */
data class TriggerState(val signature: String, val handledUpTo: Long)

/** Kept outside the routines file (SharedPreferences in the app). Holds hashes and times only. */
interface TriggerStatePort {
    fun load(): Map<String, TriggerState>
    fun save(state: Map<String, TriggerState>)
}

/**
 * Arms one alarm for the earliest time trigger across all routines, and when it (or anything
 * else) calls [rearm], hands every routine that is due to [fire] (which only posts "… is ready").
 *
 * - No saved state, or a changed trigger (edited), counts as handled up to now: saving or editing
 *   at 07:05 doesn't fire the 07:00 that just passed.
 * - A fire is due if its time is in (handled, now] and no older than the grace (30 min exact, 75
 *   min inexact: Android can deliver an inexact alarm up to an hour late). Older fires (the phone
 *   was off) are logged as missed. A clock set backwards caps "handled" at now.
 * - The state is saved before anything is fired, so a second rearm (a boot right after an alarm)
 *   can't post it twice.
 * Re-armed on app start, every routine change, the alarm itself, boot, app update, time and
 * time-zone changes and the exact-alarm permission (TriggerReceivers). Delete or clear a trigger
 * and it drops out of the plan: the alarm moves or is cancelled.
 */
class TriggerScheduler(
    private val routines: suspend () -> List<Routine>,
    private val alarm: AlarmPort,
    private val state: TriggerStatePort,
    private val fire: suspend (Routine) -> Unit,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
    private val log: EventLog,
) {
    private val lock = Mutex()

    /** Returns the time the alarm is now set for, or null when nothing is armed. */
    suspend fun rearm(reason: String): Long? = lock.withLock {
        val all = routines()
        val now = clock()
        val z = zone()
        val exact = alarm.canExact
        val grace = if (exact) GRACE_EXACT_MS else GRACE_INEXACT_MS
        val before = state.load()
        val after = HashMap<String, TriggerState>()
        val due = mutableListOf<Routine>()
        var nextAt: Long? = null

        for (r in all) {
            val event = r.trigger?.event ?: continue
            if (event is TriggerEvent.Place) continue
            val sig = signature(r)
            val prev = before[r.id]?.takeIf { it.signature == sig }
            // A small step back (network time) keeps what was handled, so the same fire isn't
            // posted twice; a bigger one (the user set the clock back) starts again from now.
            val keep = prev != null && prev.handledUpTo > now && prev.handledUpTo - now <= BACKWARD_TOLERANCE_MS
            val handled = when {
                keep -> prev!!.handledUpTo
                prev != null -> minOf(prev.handledUpTo, now)
                else -> now
            }
            val last = if (keep) null else TriggerTimes.latestBetween(event, at(handled, z), at(now, z))?.toInstant()?.toEpochMilli()
            when {
                last == null -> Unit
                now - last <= grace -> due += r
                else -> log.info("TRIGGER \"${r.name}\": missed ${describe(last, z)}, too late to post")
            }
            val mark = maxOf(handled, now)
            after[r.id] = TriggerState(sig, mark)
            TriggerTimes.next(event, at(mark, z))?.toInstant()?.toEpochMilli()?.let { t -> if (nextAt == null || t < nextAt!!) nextAt = t }
        }

        state.save(after)
        // Armed before anything is posted: a slow or killed post can't leave Nova without its next alarm.
        val armed = nextAt
        try {
            if (armed == null) {
                alarm.cancel()
                log.info("TRIGGER nothing armed ($reason)")
            } else {
                alarm.set(armed, exact)
                log.info("TRIGGER armed for ${describe(armed, z)}${if (exact) "" else ", inexact"} ($reason)")
            }
        } catch (e: Exception) {
            // The due routines are already marked handled: they must still be posted.
            log.error("TRIGGER couldn't set the alarm (${e.javaClass.simpleName})")
        }
        for (r in due) {
            log.info("TRIGGER \"${r.name}\" fired ($reason)")
            try {
                fire(r)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.error("TRIGGER \"${r.name}\": couldn't post (${e.javaClass.simpleName})")
            }
        }
        armed
    }

    companion object {
        const val GRACE_EXACT_MS = 30 * 60_000L
        const val GRACE_INEXACT_MS = 75 * 60_000L
        const val BACKWARD_TOLERANCE_MS = 60 * 60_000L

        /** When [routine]'s time trigger fires next, for the editor and the list. Null for none or a place. */
        fun nextFire(routine: Routine, now: Long, zone: ZoneId): Long? =
            routine.trigger?.event?.let { TriggerTimes.next(it, at(now, zone)) }?.toInstant()?.toEpochMilli()

        /** A hash, so the saved state says nothing about the routine (and nothing about places). */
        fun signature(routine: Routine): String {
            val event = routine.trigger?.let { Routines.encodeTrigger(it.copy(runSafeSteps = false)) }.orEmpty()
            val bytes = MessageDigest.getInstance("SHA-256").digest((routine.id + "\u0000" + event.joinToString("\u0000")).toByteArray())
            return bytes.take(12).joinToString("") { "%02x".format(it) }
        }

        private fun at(millis: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(millis).atZone(zone)

        private val LOG_TIME = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
        private fun describe(millis: Long, zone: ZoneId) = LOG_TIME.format(at(millis, zone))
    }
}
