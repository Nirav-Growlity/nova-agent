package com.nova.agent.routines.triggers

import com.nova.agent.routines.TriggerEvent
import java.time.ZonedDateTime

/**
 * When a time trigger fires. Times are local: [after]'s zone is the device's zone at the moment of
 * asking, so a time-zone change moves "07:00" to 07:00 in the new zone. A time inside a
 * spring-forward gap moves forward by the gap (ZonedDateTime.of), and in the repeated autumn hour
 * the earlier one is used, so it fires once. Pure, unit-tested.
 */
object TriggerTimes {
    /** The first occurrence strictly after [after], or null (a once trigger that has passed, a place). */
    fun next(event: TriggerEvent, after: ZonedDateTime): ZonedDateTime? = when (event) {
        is TriggerEvent.Weekly -> {
            if (event.days.isEmpty()) null
            else (0..7L).asSequence()
                .map { after.toLocalDate().plusDays(it) }
                .filter { it.dayOfWeek in event.days }
                .map { ZonedDateTime.of(it, event.time, after.zone) }
                .firstOrNull { it.isAfter(after) }
        }
        is TriggerEvent.Once -> ZonedDateTime.of(event.date, event.time, after.zone).takeIf { it.isAfter(after) }
        is TriggerEvent.Place -> null
    }

    /** The latest occurrence in (from, to], or null. Used to post a fire the alarm was late for. */
    fun latestBetween(event: TriggerEvent, from: ZonedDateTime, to: ZonedDateTime): ZonedDateTime? {
        var last: ZonedDateTime? = null
        var t = next(event, from)
        var guard = 0
        while (t != null && !t.isAfter(to) && guard++ < MAX_STEPS) {
            last = t
            t = next(event, t)
        }
        return last
    }

    /** More than a year of daily occurrences; a clock that jumped further is treated as "nothing due". */
    private const val MAX_STEPS = 400
}
