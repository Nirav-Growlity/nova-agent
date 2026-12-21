package com.nova.agent.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.core.AppGraph
import com.nova.agent.core.quietly
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import com.nova.agent.routines.triggers.TriggerFire
import com.nova.agent.routines.triggers.TriggerScheduler
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** How the editor groups triggers; arrival and leaving come with place pins. */
internal enum class TriggerKind(val label: String) { NONE("None"), DAYS("On days"), ONCE("Once") }

internal fun TriggerEvent?.kind(): TriggerKind = when (this) {
    is TriggerEvent.Weekly -> TriggerKind.DAYS
    is TriggerEvent.Once -> TriggerKind.ONCE
    else -> TriggerKind.NONE
}

private val TIME = Regex("""^\s*([01]?\d|2[0-3])[:.]([0-5]\d)\s*$""")
private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val NEXT = DateTimeFormatter.ofPattern("EEE d MMM 'at' HH:mm", Locale.getDefault())

internal fun parseTime(text: String): LocalTime? =
    TIME.find(text)?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

/**
 * Settings → Routines → editor: when the routine comes up by itself. A trigger only posts
 * "… is ready. Tap to run."; the steps run when the user taps. The opt-in to run on the trigger
 * alone is offered only for routines made of simple steps (TriggerFire.SIMPLE_STEPS).
 */
@Composable
internal fun RoutineTriggerSection(
    graph: AppGraph,
    trigger: RoutineTrigger?,
    steps: List<RoutineStep>,
    problems: List<String>,
    onChange: (RoutineTrigger?) -> Unit,
    /** False while the time can't be read, so the editor won't save the routine without its trigger. */
    onValid: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var kind by remember { mutableStateOf(trigger?.event.kind()) }
    var timeText by remember { mutableStateOf(trigger?.event.timeOrNull()?.let(HM::format) ?: "07:00") }
    var days by remember { mutableStateOf((trigger?.event as? TriggerEvent.Weekly)?.days ?: WEEKDAYS) }
    var tomorrow by remember {
        mutableStateOf((trigger?.event as? TriggerEvent.Once)?.date?.isAfter(LocalDate.now()) == true)
    }
    var safe by remember { mutableStateOf(trigger?.runSafeSteps == true) }
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }

    val time = parseTime(timeText)
    val canAlone = TriggerFire.canRunAlone(steps)

    fun publish(k: TriggerKind = kind, t: LocalTime? = time, d: Set<DayOfWeek> = days, tm: Boolean = tomorrow, s: Boolean = safe) {
        val event = when (k) {
            TriggerKind.NONE -> null
            TriggerKind.DAYS -> t?.let { TriggerEvent.Weekly(it, d) }
            TriggerKind.ONCE -> t?.let { TriggerEvent.Once(LocalDate.now().plusDays(if (tm) 1 else 0), it) }
        }
        onValid(k == TriggerKind.NONE || t != null)
        onChange(event?.let { RoutineTrigger(it, runSafeSteps = s && canAlone) })
    }

    Panel(modifier) {
        PanelTitle("Start by itself", NovaIcons.Bell)
        Hint("At the time you set, Nova shows \"… is ready. Tap to run.\" Nothing runs until you tap it.")
        Segmented(TriggerKind.entries, kind, { it.label }) { kind = it; publish(k = it) }

        if (kind != TriggerKind.NONE) {
            NovaField(
                timeText, { v -> timeText = v.take(5); publish(t = parseTime(v)) }, "07:00",
                label = "Time (24-hour)",
                error = if (time == null) "Enter a time like 07:00 or 18:30." else null,
            )
        }
        if (kind == TriggerKind.DAYS) {
            Eyebrow("Days")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.entries.forEach { day ->
                    val on = day in days
                    NovaButton(
                        day.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                        { days = if (on) days - day else days + day; publish(d = days) },
                        tone = if (on) Tone.Tonal else Tone.Ghost,
                    )
                }
            }
        }
        if (kind == TriggerKind.ONCE) {
            Segmented(listOf(false, true), tomorrow, { if (it) "Tomorrow" else "Today" }) { tomorrow = it; publish(tm = it) }
        }

        if (kind != TriggerKind.NONE) {
            problems.forEach { Hint(it, Nova.danger) }
            val draft = trigger?.let { Routine("draft", "draft", steps, it) }
            val next = draft?.let { TriggerScheduler.nextFire(it, System.currentTimeMillis(), ZoneId.systemDefault()) }
            if (next != null && problems.isEmpty()) {
                Hint("Next: ${NEXT.format(Instant.ofEpochMilli(next).atZone(ZoneId.systemDefault()))}", Nova.textDim)
            }
            // Read again on resume: the user may have just allowed it in Android settings.
            val exact = remember(resumed) { graph.triggerAlarm.canExact }
            if (!exact) {
                Hint("Alarms & reminders is off for Nova, so Android may post this up to an hour late.", Nova.textFaint)
                NovaButton("Allow exact times", {
                    quietly {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }, tone = Tone.Ghost)
            }
            if (canAlone) {
                ToggleRow(
                    "Run without asking", safe, { safe = it; publish(s = it) },
                    subtitle = "Only when the phone is unlocked and Nova is idle, never in quiet hours. Otherwise it waits for your tap.",
                )
            }
        }
    }
}

private fun TriggerEvent?.timeOrNull(): LocalTime? = when (this) {
    is TriggerEvent.Weekly -> time
    is TriggerEvent.Once -> time
    else -> null
}

/** One line for the routine list: "Weekdays at 07:00", "Once, Mon 21 Dec at 18:30". */
internal fun triggerSummary(t: RoutineTrigger): String {
    val base = when (val e = t.event) {
        is TriggerEvent.Weekly -> "${daysLabel(e.days)} at ${HM.format(e.time)}"
        is TriggerEvent.Once -> {
            val at = java.time.ZonedDateTime.of(e.date, e.time, ZoneId.systemDefault())
            if (at.isAfter(java.time.ZonedDateTime.now())) "Once, ${NEXT.format(at)}" else "Once, already passed"
        }
        is TriggerEvent.Place -> if (e.arriving) "When you arrive at ${e.place}" else "When you leave ${e.place}"
    }
    return if (t.runSafeSteps) "$base · runs without asking" else base
}

private fun daysLabel(days: Set<DayOfWeek>): String = when (days) {
    DayOfWeek.entries.toSet() -> "Every day"
    WEEKDAYS -> "Weekdays"
    setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> "Weekends"
    else -> DayOfWeek.entries.filter { it in days }.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
}
