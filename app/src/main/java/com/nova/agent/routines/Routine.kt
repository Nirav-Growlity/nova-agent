package com.nova.agent.routines

import com.nova.agent.core.LineEscape
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** One step: an ordinary tool call with fixed arguments, run through ActionExecutor like any other. */
data class RoutineStep(val tool: String, val args: Map<String, String>)

/** When a routine's trigger fires (M7). Times are local and read in the device's current zone. */
sealed class TriggerEvent {
    /** Every week on [days] at [time] ("every weekday at 7:00"). */
    data class Weekly(val time: LocalTime, val days: Set<DayOfWeek>) : TriggerEvent()

    /** Once, at [time] on [date] ("once at 18:30 today"). */
    data class Once(val date: LocalDate, val time: LocalTime) : TriggerEvent()

    /** Arriving at or leaving a remembered place, by its memory name. Coordinates live in PlacePins only. */
    data class Place(val place: String, val arriving: Boolean) : TriggerEvent()
}

/**
 * A trigger never runs a routine: it posts "… is ready. Tap to run." With [runSafeSteps] (only for
 * routines whose every step is simple, see TriggerFire), the steps may run on the trigger alone,
 * still through ActionPolicy, which refuses anything else.
 */
data class RoutineTrigger(val event: TriggerEvent, val runSafeSteps: Boolean = false)

/** A named, user-defined sequence of steps ("Good morning"), made in Settings or by voice (M7). */
data class Routine(
    val id: String,
    val name: String,
    val steps: List<RoutineStep>,
    val trigger: RoutineTrigger? = null,
)

/** The file format. Pure, unit-tested. */
object Routines {
    /**
     * `R <tab> id <tab> name`, then an optional trigger line (M7), then one
     * `S <tab> tool <tab> key=value <tab> ...` line per step. Every field is escaped (backslash,
     * tab, newline), so messages survive unchanged. Trigger lines:
     * `T weekly HH:MM MON,TUE safe=0|1`, `T once YYYY-MM-DD HH:MM safe=0|1`, `T arrive|leave <place> safe=0|1`.
     */
    fun encode(list: List<Routine>): String = buildString {
        for (r in list) {
            append("R\t").append(LineEscape.escape(r.id)).append('\t').append(LineEscape.escape(r.name)).append('\n')
            r.trigger?.let { append("T\t").append(encodeTrigger(it).joinToString("\t") { f -> LineEscape.escape(f) }).append('\n') }
            for (s in r.steps) {
                append("S\t").append(LineEscape.escape(s.tool))
                for ((k, v) in s.args) append('\t').append(LineEscape.escape(k)).append('=').append(LineEscape.escape(v))
                append('\n')
            }
        }
    }.trimEnd('\n')

    /** Corrupt lines are skipped; steps before any routine line and routines without steps are dropped. */
    fun decode(text: String): List<Routine> {
        val out = mutableListOf<Routine>()
        var current: Routine? = null
        fun flush() { current?.takeIf { it.steps.isNotEmpty() }?.let(out::add); current = null }
        for (line in text.lines()) {
            val parts = line.split('\t')
            when (parts[0]) {
                "R" -> {
                    flush()
                    if (parts.size == 3 && parts[1].isNotBlank() && parts[2].isNotBlank()) {
                        current = Routine(LineEscape.unescape(parts[1]), LineEscape.unescape(parts[2]), emptyList())
                    }
                }
                "T" -> {
                    val r = current ?: continue
                    // A trigger line that can't be read is dropped; the routine is kept.
                    current = r.copy(trigger = decodeTrigger(parts.drop(1).map(LineEscape::unescape)))
                }
                "S" -> {
                    val r = current ?: continue
                    if (parts.size < 2 || parts[1].isBlank()) continue
                    val args = parts.drop(2).mapNotNull { field ->
                        val eq = field.indexOf('=')
                        if (eq <= 0) null else LineEscape.unescape(field.substring(0, eq)) to LineEscape.unescape(field.substring(eq + 1))
                    }.toMap()
                    current = r.copy(steps = r.steps + RoutineStep(LineEscape.unescape(parts[1]), args))
                }
            }
        }
        flush()
        return out
    }

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun encodeTrigger(t: RoutineTrigger): List<String> {
        val safe = "safe=${if (t.runSafeSteps) 1 else 0}"
        return when (val e = t.event) {
            is TriggerEvent.Weekly -> listOf("weekly", TIME.format(e.time), DayOfWeek.entries.filter { it in e.days }.joinToString(",") { it.name.take(3) }, safe)
            is TriggerEvent.Once -> listOf("once", e.date.toString(), TIME.format(e.time), safe)
            is TriggerEvent.Place -> listOf(if (e.arriving) "arrive" else "leave", e.place, safe)
        }
    }

    fun decodeTrigger(fields: List<String>): RoutineTrigger? = runCatching {
        val safe = fields.lastOrNull() == "safe=1"
        val event = when (fields.firstOrNull()) {
            "weekly" -> TriggerEvent.Weekly(
                LocalTime.parse(fields[1], TIME),
                fields[2].split(',').filter { it.isNotBlank() }.map { d -> DayOfWeek.entries.first { it.name.take(3) == d } }.toSet(),
            )
            "once" -> TriggerEvent.Once(LocalDate.parse(fields[1]), LocalTime.parse(fields[2], TIME))
            "arrive", "leave" -> TriggerEvent.Place(fields[1].takeIf { it.isNotBlank() } ?: return null, arriving = fields[0] == "arrive")
            else -> return null
        }
        RoutineTrigger(event, safe)
    }.getOrNull()
}
