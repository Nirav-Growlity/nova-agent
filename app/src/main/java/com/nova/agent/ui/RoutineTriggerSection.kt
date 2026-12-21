package com.nova.agent.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.context.Facts
import com.nova.agent.context.SavedPlace
import com.nova.agent.core.AppGraph
import com.nova.agent.core.quietly
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineTrigger
import com.nova.agent.routines.TriggerEvent
import com.nova.agent.routines.triggers.FenceScheduler
import com.nova.agent.routines.triggers.PlacePins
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
import kotlinx.coroutines.launch

/** The editor's trigger choices. */
internal enum class TriggerKind { NONE, DAYS, ONCE, ARRIVE, LEAVE }

private enum class TriggerGroup(val label: String) { NONE("None"), TIME("Time"), PLACE("Place") }

private val TriggerKind.group get() = when (this) {
    TriggerKind.NONE -> TriggerGroup.NONE
    TriggerKind.DAYS, TriggerKind.ONCE -> TriggerGroup.TIME
    TriggerKind.ARRIVE, TriggerKind.LEAVE -> TriggerGroup.PLACE
}

internal fun TriggerEvent?.kind(): TriggerKind = when (this) {
    is TriggerEvent.Weekly -> TriggerKind.DAYS
    is TriggerEvent.Once -> TriggerKind.ONCE
    is TriggerEvent.Place -> if (arriving) TriggerKind.ARRIVE else TriggerKind.LEAVE
    null -> TriggerKind.NONE
}

private val TIME = Regex("""^\s*([01]?\d|2[0-3])[:.]([0-5]\d)\s*$""")
private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val NEXT = DateTimeFormatter.ofPattern("EEE d MMM 'at' HH:mm", Locale.getDefault())

internal fun parseTime(text: String): LocalTime? =
    TIME.find(text)?.let { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

/**
 * Settings → Routines → editor: when the routine comes up by itself, at a time or on arriving at or
 * leaving a remembered place. A trigger only posts "… is ready. Tap to run."; the steps run when the
 * user taps. The opt-in to run on the trigger alone is offered only for routines made of simple
 * steps (TriggerFire.SIMPLE_STEPS). A place's location is set only by the user standing there.
 */
@Composable
internal fun RoutineTriggerSection(
    graph: AppGraph,
    trigger: RoutineTrigger?,
    steps: List<RoutineStep>,
    problems: List<String>,
    onChange: (RoutineTrigger?) -> Unit,
    /** False while the time can't be read or no place is chosen, so the editor won't save without its trigger. */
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
    var place by remember { mutableStateOf((trigger?.event as? TriggerEvent.Place)?.place) }
    var safe by remember { mutableStateOf(trigger?.runSafeSteps == true) }
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }

    val facts by graph.memory.all.collectAsState()
    val pins by graph.pins.all.collectAsState()
    val places = Facts.places(facts)
    val pinned = PlacePins.prune(pins, places).map { it.placeKey }.toSet()

    val time = parseTime(timeText)
    val canAlone = TriggerFire.canRunAlone(steps)

    fun publish(k: TriggerKind = kind, t: LocalTime? = time, d: Set<DayOfWeek> = days, tm: Boolean = tomorrow, p: String? = place, s: Boolean = safe) {
        val event = when (k) {
            TriggerKind.NONE -> null
            TriggerKind.DAYS -> t?.let { TriggerEvent.Weekly(it, d) }
            TriggerKind.ONCE -> t?.let { TriggerEvent.Once(LocalDate.now().plusDays(if (tm) 1 else 0), it) }
            TriggerKind.ARRIVE, TriggerKind.LEAVE -> p?.let { TriggerEvent.Place(it, arriving = k == TriggerKind.ARRIVE) }
        }
        onValid(k == TriggerKind.NONE || event != null)
        onChange(event?.let { RoutineTrigger(it, runSafeSteps = s && canAlone) })
    }

    Panel(modifier) {
        PanelTitle("Start by itself", NovaIcons.Bell)
        Hint("When the time comes or you arrive or leave, Nova shows \"… is ready. Tap to run.\" Nothing runs until you tap it.")
        Segmented(TriggerGroup.entries, kind.group, { it.label }) { g ->
            val k = when (g) {
                TriggerGroup.NONE -> TriggerKind.NONE
                TriggerGroup.TIME -> if (kind.group == g) kind else TriggerKind.DAYS
                TriggerGroup.PLACE -> if (kind.group == g) kind else TriggerKind.ARRIVE
            }
            kind = k; publish(k = k)
        }

        when (kind.group) {
            TriggerGroup.TIME -> {
                Segmented(listOf(TriggerKind.DAYS, TriggerKind.ONCE), kind, { if (it == TriggerKind.DAYS) "On days" else "Once" }) {
                    kind = it; publish(k = it)
                }
                NovaField(
                    timeText, { v -> timeText = v.take(5); publish(t = parseTime(v.take(5))) }, "07:00",
                    label = "Time (24-hour)",
                    error = if (time == null) "Enter a time like 07:00 or 18:30." else null,
                )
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
                } else {
                    Segmented(listOf(false, true), tomorrow, { if (it) "Tomorrow" else "Today" }) { tomorrow = it; publish(tm = it) }
                }
            }
            TriggerGroup.PLACE -> {
                Segmented(listOf(TriggerKind.ARRIVE, TriggerKind.LEAVE), kind, { if (it == TriggerKind.ARRIVE) "When I arrive" else "When I leave" }) {
                    kind = it; publish(k = it)
                }
                PlaceChooser(graph, places, pinned, place, resumed) { place = it; publish(p = it) }
            }
            TriggerGroup.NONE -> Unit
        }

        if (kind != TriggerKind.NONE) {
            problems.forEach { Hint(it, Nova.danger) }
            if (kind.group == TriggerGroup.TIME) {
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

/**
 * Pick a remembered place and set where it is. The location is read once, when the user taps "Use
 * where I am now" while there, and stays on the phone (encrypted). Place triggers also need
 * location "Allow all the time", or Android won't report arriving and leaving.
 */
@Composable
private fun PlaceChooser(
    graph: AppGraph,
    places: List<SavedPlace>,
    pinned: Set<String>,
    selected: String?,
    resumed: Int,
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var locating by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val fine = remember(resumed, locating) { graph.locator.hasFine }
    val background = remember(resumed, locating) { graph.locator.hasBackground }

    if (places.isEmpty()) {
        Hint("Nova doesn't know any places yet. Say \"remember my gym is …\", or add one in Settings, Memory.", Nova.textFaint)
        return
    }
    Eyebrow("Place")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        places.forEach { p ->
            val on = selected != null && Facts.matchKey(p.name) == Facts.matchKey(selected)
            NovaButton(Facts.withoutMy(p.name), { message = null; onSelect(p.name) }, tone = if (on) Tone.Tonal else Tone.Ghost)
        }
    }
    val place = places.firstOrNull { selected != null && Facts.matchKey(it.name) == Facts.matchKey(selected) } ?: return
    val name = Facts.withoutMy(place.name)

    fun pinHere() {
        locating = true
        message = null
        scope.launch {
            val fix = graph.locator.current()
            // The place may have been forgotten or moved while Nova was looking: pin only what's remembered now.
            val still = graph.memory.places().firstOrNull {
                Facts.matchKey(it.name) == Facts.matchKey(place.name) && it.address == place.address
            }
            message = if (fix == null) {
                "Couldn't get your location. Turn on location and try again."
            } else if (still == null) {
                "$name changed in memory while Nova was finding you. Choose the place again."
            } else {
                runCatching { graph.pins.set(place, fix.latitude, fix.longitude) }
                    .fold({ "Location set for $name." }, { it.message ?: "Couldn't save the location." })
            }
            locating = false
        }
    }
    val askFine = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) pinHere()
        else message = "Nova needs precise location to set where $name is."
    }

    if (Facts.matchKey(place.name) in pinned) {
        Hint("Location set for $name. Nova notices within about ${FenceScheduler.RADIUS_M.toInt()} m.", Nova.textDim)
    } else {
        Hint(
            "Set where $name is: go there and tap Use where I am now. Nova reads your location when you tap it, " +
                "and when it sets up a place trigger (also after a restart or update), to know if you're already there. It stays on this phone and is never sent to Claude.",
            Nova.textFaint,
        )
    }
    NovaButton(
        if (Facts.matchKey(place.name) in pinned) "Set again from here" else "Use where I am now",
        {
            if (fine) pinHere()
            else askFine.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        },
        tone = Tone.Tonal, icon = NovaIcons.Pin, busy = locating, busyLabel = "Finding you…",
    )
    message?.let { Hint(it, if (it.startsWith("Location set")) Nova.textDim else Nova.danger) }
    if (!background) {
        Hint("Android only tells Nova you arrived or left if location is set to Allow all the time.", Nova.textFaint)
        NovaButton("Open location permission", {
            quietly {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }, tone = Tone.Ghost)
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
