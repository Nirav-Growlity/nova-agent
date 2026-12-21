package com.nova.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nova.agent.context.Fact
import com.nova.agent.context.FactKind
import com.nova.agent.context.MemoryRules
import com.nova.agent.context.Preference
import com.nova.agent.core.AppGraph
import kotlinx.coroutines.launch

/**
 * Settings → Memory (M6): every fact Nova remembers, to add, edit, delete or forget all at once.
 * Edits go through the same MemoryRules as the remember tool, so a number or a secret can't be
 * saved from here either.
 */
@Composable
fun MemoryScreen(graph: AppGraph, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val facts by graph.memory.all.collectAsState()
    var editing by remember { mutableStateOf<Fact?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Fact?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun write(change: suspend () -> Unit) = scope.launch {
        error = runCatching { change() }.exceptionOrNull()?.let { it.message ?: "Couldn't change your memory." }
    }

    ScreenColumn(
        title = "Memory",
        subtitle = "What Nova remembers about you. Stored encrypted on this phone. Only the facts that fit a request are sent to Claude with it.",
        trailing = { NovaButton("Done", onBack, tone = Tone.Ghost) },
    ) {
        if (adding || editing != null) {
            FactEditor(graph, editing, onClose = { adding = false; editing = null })
        } else {
            NovaButton("Add a fact", { adding = true }, tone = Tone.Tonal)
        }
        error?.let { Hint(it, Nova.danger) }

        FactKind.entries.forEachIndexed { i, kind ->
            val ofKind = facts.filter { it.kind == kind }.sortedBy { it.key }
            Panel(Modifier.enter(i + 1)) {
                PanelTitle(
                    when (kind) {
                        FactKind.PLACE -> "Places"
                        FactKind.PERSON -> "People"
                        FactKind.PREFERENCE -> "Preferences"
                    },
                    when (kind) {
                        FactKind.PLACE -> NovaIcons.Pin
                        FactKind.PERSON -> NovaIcons.Phone
                        FactKind.PREFERENCE -> NovaIcons.Tune
                    },
                )
                if (ofKind.isEmpty()) Hint(emptyText(kind), Nova.textFaint)
                ofKind.forEach { fact ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(keyLabel(fact), style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                            Hint(fact.value)
                        }
                        if (confirmDelete == fact) {
                            NovaButton("Delete", { confirmDelete = null; write { graph.memory.remove(fact) } }, tone = Tone.Danger)
                            NovaButton("Keep", { confirmDelete = null }, tone = Tone.Ghost)
                        } else {
                            NovaButton("Edit", { adding = false; editing = fact }, tone = Tone.Ghost)
                            NovaButton("Delete", { confirmDelete = fact }, tone = Tone.Ghost)
                        }
                    }
                }
            }
        }

        Panel(Modifier.enter(5)) {
            PanelTitle("Forget everything", NovaIcons.Trash)
            Hint("Deletes every place, person and preference above, and where you set places to be for routines. Saved places in Settings, learned names and routines stay.")
            // Can't be undone and takes every fact with it, so it's a press-and-hold.
            HoldButton(
                if (facts.size == 1) "Hold to forget 1 fact" else "Hold to forget all ${facts.size} facts",
                { write { graph.memory.clear(); graph.pins.clear() } },
                enabled = facts.isNotEmpty(),
                disabledReason = "Nothing to forget yet",
                confirmTitle = "Forget everything",
                confirmBody = if (facts.size == 1) "Nova forgets the one fact it remembers. This can't be undone."
                else "Nova forgets all ${facts.size} facts. This can't be undone.",
            )
        }
    }
}

/** Add (when [editing] is null) or edit one fact, checked by MemoryRules before it's saved. */
@Composable
private fun FactEditor(graph: AppGraph, editing: Fact?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kind by remember(editing) { mutableStateOf(editing?.kind ?: FactKind.PLACE) }
    var key by remember(editing) { mutableStateOf(editing?.takeIf { it.kind != FactKind.PREFERENCE }?.key ?: "") }
    var preference by remember(editing) {
        mutableStateOf(editing?.takeIf { it.kind == FactKind.PREFERENCE }?.let { Preference.of(it.key) } ?: Preference.MUSIC_APP)
    }
    var value by remember(editing) { mutableStateOf(editing?.value ?: "") }
    var problem by remember(editing) { mutableStateOf<String?>(null) }

    Panel(Modifier.enter(0)) {
        PanelTitle(if (editing == null) "Add a fact" else "Edit fact")
        if (editing == null) {
            Segmented(FactKind.entries, kind, { it.label.replaceFirstChar(Char::uppercase) }, { kind = it; problem = null })
        }
        when (kind) {
            FactKind.PLACE -> NovaField(key, { key = it; problem = null }, "gym, mom's house", label = "Name")
            FactKind.PERSON -> NovaField(key, { key = it; problem = null }, "mom, my boss", label = "Who")
            FactKind.PREFERENCE -> {
                Eyebrow("Preference")
                Segmented(Preference.entries, preference, { it.label.replaceFirstChar(Char::uppercase) }, { preference = it; problem = null })
            }
        }
        NovaField(
            value, { value = it; problem = null },
            placeholder = when (kind) {
                FactKind.PLACE -> "Cult, HSR Layout, Bengaluru"
                FactKind.PERSON -> "The contact's name, exactly as saved"
                FactKind.PREFERENCE -> when (preference) {
                    Preference.MUSIC_APP -> "Spotify, YouTube Music, JioSaavn"
                    Preference.NAV_MODE -> "driving, two-wheeler, walking, cycling"
                    Preference.REPLY_LANGUAGE -> "Hindi"
                    Preference.QUIET_HOURS -> "22:00-07:00"
                }
            },
            label = if (kind == FactKind.PERSON) "Contact" else "Value",
            // Most refusals are about the value (a number, a secret); the fix sits right under it.
            error = problem,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NovaButton("Save", {
                scope.launch {
                    val k = if (kind == FactKind.PREFERENCE) preference.key else key
                    val names = if (kind == FactKind.PERSON) graph.contacts.names(limit = Int.MAX_VALUE) else emptyList()
                    when (val v = MemoryRules.check(kind, k, value, names, System.currentTimeMillis())) {
                        is MemoryRules.Verdict.Refuse -> problem = v.toUser
                        is MemoryRules.Verdict.Ok -> {
                            val result = runCatching {
                                if (editing != null) graph.memory.replace(editing, v.fact) else graph.memory.put(v.fact)
                            }
                            result.exceptionOrNull()?.let { problem = it.message ?: "Couldn't save." } ?: onClose()
                        }
                    }
                }
            }, tone = Tone.Primary, enabled = value.isNotBlank() && (kind == FactKind.PREFERENCE || key.isNotBlank()),
                disabledReason = when {
                    kind == FactKind.PLACE && key.isBlank() -> "Name the place first"
                    kind == FactKind.PERSON && key.isBlank() -> "Say who it is first"
                    kind == FactKind.PERSON -> "Add the contact first"
                    else -> "Fill in the value first"
                })
            NovaButton("Cancel", onClose, tone = Tone.Ghost)
        }
    }
}

private fun keyLabel(fact: Fact): String =
    if (fact.kind == FactKind.PREFERENCE) Preference.of(fact.key)?.label?.replaceFirstChar(Char::uppercase) ?: fact.key
    else fact.key.replaceFirstChar(Char::uppercase)

private fun emptyText(kind: FactKind): String = when (kind) {
    FactKind.PLACE -> "None yet. Say \"remember my gym is Cult, HSR Layout\"."
    FactKind.PERSON -> "None yet. Say \"remember that my boss is Rahul Verma\"."
    FactKind.PREFERENCE -> "None yet. Say \"I prefer Spotify for music\"."
}
