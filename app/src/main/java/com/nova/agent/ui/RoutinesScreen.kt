package com.nova.agent.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineRules
import com.nova.agent.routines.RoutineStep
import com.nova.agent.routines.RoutineSteps
import com.nova.agent.routines.StepField
import com.nova.agent.routines.TriggerEvent
import com.nova.agent.routines.triggers.TriggerFire
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.launch

/**
 * Settings → Routines (M6): named step lists the user runs by saying or typing the name. Every
 * step is an ordinary tool call when it runs, so it asks, refuses and stops exactly as it would
 * on its own; saving checks the steps against RoutineRules (allowlist, apps, contacts, no
 * numbers, secrets or payments).
 */
@Composable
fun RoutinesScreen(graph: AppGraph, onBack: () -> Unit, onRun: (Routine) -> Unit) {
    val scope = rememberCoroutineScope()
    val routines by graph.routines.all.collectAsState()
    var editing by remember { mutableStateOf<Routine?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    editing?.let { r ->
        RoutineEditor(graph, r, onClose = { editing = null })
        return
    }

    ScreenColumn(
        title = "Routines",
        subtitle = "Say or type a routine's name (\"run good morning\") and Nova does each step in order. " +
            "Steps that need a yes still ask, one by one.",
        trailing = { NovaButton("Done", onBack, tone = Tone.Ghost) },
    ) {
        // With no routines the empty state below offers this, so it isn't shown twice.
        if (routines.isNotEmpty()) NovaButton(
            "New routine", { editing = Routine("", "", emptyList()) },
            tone = Tone.Tonal, icon = NovaIcons.Plus, enabled = routines.size < RoutineRules.MAX_ROUTINES,
            disabledReason = "You have the most routines Nova keeps (${RoutineRules.MAX_ROUTINES}). Delete one to add another.",
        )
        error?.let { Hint(it, Nova.danger) }
        if (routines.isEmpty()) {
            Panel(Modifier.enter(1)) {
                EmptyState(
                    NovaIcons.Layers,
                    "No routines yet",
                    "A routine is a list of steps you start by name. For example \"good morning\": say my next alarm, then play my morning playlist.",
                    action = { NovaButton("New routine", { editing = Routine("", "", emptyList()) }, tone = Tone.Primary, icon = NovaIcons.Plus) },
                )
            }
        }
        routines.forEachIndexed { i, r ->
            Panel(Modifier.enter(i + 1)) {
                PanelTitle(r.name, NovaIcons.Layers)
                r.trigger?.let { Hint(triggerSummary(it), Nova.textFaint) }
                r.steps.forEachIndexed { n, step -> Hint("${n + 1}. ${RoutineSteps.describe(step)}") }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NovaButton("Run now", { onRun(r) }, tone = Tone.Tonal, icon = NovaIcons.Play)
                    NovaButton("Edit", { editing = r }, tone = Tone.Ghost)
                }
                // Set apart from Run and Edit, and held: the steps go with it.
                Hairline()
                HoldButton(
                    "Hold to delete", {
                        scope.launch {
                            error = runCatching { graph.routines.delete(r.id) }.exceptionOrNull()?.let { it.message ?: "Couldn't delete the routine." }
                        }
                    },
                    confirmTitle = "Delete \"${r.name}\"",
                    confirmBody = "Nova forgets this routine and its ${r.steps.size} ${if (r.steps.size == 1) "step" else "steps"}. This can't be undone.",
                )
            }
        }
    }
}

@Composable
private fun RoutineEditor(graph: AppGraph, original: Routine, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember(original) { mutableStateOf(original.name) }
    val steps = remember(original) { mutableStateListOf<RoutineStep>().apply { addAll(original.steps) } }
    var problems by remember(original) { mutableStateOf<List<RoutineRules.Problem>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    // A once trigger that has already fired isn't carried into the editor.
    var trigger by remember(original) {
        mutableStateOf(original.trigger?.takeUnless { t ->
            val e = t.event
            e is TriggerEvent.Once && !ZonedDateTime.of(e.date, e.time, ZoneId.systemDefault()).isAfter(ZonedDateTime.now())
        })
    }
    var triggerValid by remember(original) { mutableStateOf(true) }
    val passedOnce = original.trigger != null && trigger == null

    ScreenColumn(
        title = if (original.id.isBlank()) "New routine" else "Edit routine",
        trailing = { NovaButton("Cancel", onClose, tone = Tone.Ghost) },
    ) {
        Panel(Modifier.enter(1)) {
            NovaField(
                name, { name = it; problems = problems.filter { p -> p.step != null } }, "good morning",
                label = "Name, as you'll say it",
                error = problems.filter { it.step == null && !it.trigger }.joinToString("\n") { it.message }.ifEmpty { null },
            )
        }

        // Problems are by step number, so they are cleared whenever the steps change.
        fun edit(change: () -> Unit) { change(); problems = problems.filter { it.step == null } }

        steps.forEachIndexed { i, step ->
            val spec = RoutineSteps.spec(step.tool)
            Panel(Modifier.enter(i + 2)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Eyebrow("Step ${i + 1}")
                        Text(spec?.label ?: "Step Nova no longer supports", style = MaterialTheme.typography.titleMedium, color = Nova.text)
                    }
                    StepIcon(NovaIcons.Arrow, "Move step ${i + 1} up", -90f, enabled = i > 0) {
                        edit { steps.add(i - 1, steps.removeAt(i)) }
                    }
                    StepIcon(NovaIcons.Arrow, "Move step ${i + 1} down", 90f, enabled = i < steps.lastIndex) {
                        edit { steps.add(i + 1, steps.removeAt(i)) }
                    }
                    StepIcon(NovaIcons.Trash, "Delete step ${i + 1}", 0f) { edit { steps.removeAt(i) } }
                }
                spec?.fields?.forEach { field ->
                    StepFieldInput(field, step.args[field.key].orEmpty()) { v ->
                        steps[i] = step.copy(args = step.args + (field.key to v))
                    }
                }
                problems.filter { it.step == i }.forEach { Hint(it.message, Nova.danger) }
            }
        }

        Panel(Modifier.enter(steps.size + 2)) {
            PanelTitle("Add a step")
            if (steps.size >= RoutineRules.MAX_STEPS) {
                Hint("A routine can have at most ${RoutineRules.MAX_STEPS} steps.", Nova.textFaint)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoutineSteps.specs.forEach { spec ->
                        NovaButton(spec.label, {
                            edit { steps.add(RoutineStep(spec.tool, spec.fields.filter { it.default.isNotEmpty() }.associate { it.key to it.default })) }
                        }, tone = Tone.Ghost)
                    }
                }
            }
        }

        if (passedOnce) Hint("This routine's one-time start has passed, so saving removes it. Set a new time below.", Nova.textFaint)
        RoutineTriggerSection(
            graph, trigger, steps.toList(), problems.filter { it.trigger }.map { it.message },
            onChange = { trigger = it; problems = problems.filter { p -> !p.trigger } },
            onValid = { triggerValid = it },
            modifier = Modifier.enter(steps.size + 3),
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NovaButton("Save routine", {
                saving = true
                scope.launch {
                    val list = steps.toList()
                    // Steps changed after the opt-in was set: it only covers simple steps.
                    val t = trigger?.let { if (it.runSafeSteps && !TriggerFire.canRunAlone(list)) it.copy(runSafeSteps = false) else it }
                    val result = runCatching { graph.routineChecker.save(original.copy(name = name, steps = list, trigger = t)) }
                    saving = false
                    result.fold(
                        onSuccess = { found -> if (found.isEmpty()) onClose() else problems = found },
                        onFailure = { problems = listOf(RoutineRules.Problem(null, it.message ?: "Couldn't save the routine.")) },
                    )
                }
            }, tone = Tone.Primary, icon = NovaIcons.Check, enabled = name.isNotBlank() && steps.isNotEmpty() && triggerValid,
                busy = saving, busyLabel = "Checking…",
                disabledReason = when {
                    name.isBlank() -> "Name the routine first"
                    steps.isEmpty() -> "Add at least one step first"
                    else -> "Enter the time first"
                })
            NovaButton("Cancel", onClose, tone = Tone.Ghost)
        }
        Hint("Nova checks apps and contacts when you save. Payment apps, passwords, PINs and phone numbers can't be in a routine.", Nova.textFaint)
    }
}

@Composable
private fun StepIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, rotation: Float, enabled: Boolean = true, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    IconButton(
        onClick, Modifier.pressScale(source).focusRing(source, CircleShape), enabled = enabled, interactionSource = source,
    ) {
        Icon(icon, description, tint = if (enabled) Nova.textDim else Nova.textFaint.copy(alpha = 0.4f), modifier = Modifier.size(18.dp).rotate(rotation))
    }
}

@Composable
private fun StepFieldInput(field: StepField, value: String, onChange: (String) -> Unit) {
    val label = if (field.required) field.label else "${field.label} (optional)"
    when (field.kind) {
        StepField.Kind.CHOICE -> {
            Eyebrow(label)
            val current = value.ifEmpty { field.default }
            if (field.choices.size <= 4) {
                Segmented(field.choices, current, ::choiceLabel, onChange)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    field.choices.forEach { c ->
                        NovaButton(choiceLabel(c), { onChange(c) }, tone = if (c == current) Tone.Tonal else Tone.Ghost)
                    }
                }
            }
        }
        StepField.Kind.LONG_TEXT -> NovaField(
            value, { onChange(it.take(field.maxLength)) }, "", label = label,
            singleLine = false, minLines = 2, imeAction = ImeAction.Default,
        )
        StepField.Kind.NUMBER -> NovaField(value, { v -> onChange(v.filter(Char::isDigit).take(6)) }, "${field.min}-${field.max}", label = label)
        StepField.Kind.APP -> NovaField(value, { onChange(it.take(field.maxLength)) }, "App name, as on the home screen", label = label)
        StepField.Kind.CONTACT -> NovaField(value, { onChange(it.take(field.maxLength)) }, "Contact name", label = label)
        StepField.Kind.TEXT -> NovaField(value, { onChange(it.take(field.maxLength)) }, "", label = label)
    }
}

private fun choiceLabel(choice: String): String = when (choice) {
    "any" -> "Any"
    "two_wheeler" -> "Two-wheeler"
    "youtube_music" -> "YouTube Music"
    "jiosaavn" -> "JioSaavn"
    "amazon_music" -> "Amazon Music"
    else -> choice.replace('_', ' ').replaceFirstChar(Char::uppercase)
}
