package com.nova.agent.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.voice.tts.NovaVoiceModel
import com.nova.agent.voice.tts.NovaVoiceStore
import com.nova.agent.voice.tts.SpeakingVoice
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The voice Nova speaks with: download it, pick one, hear it, delete it. */
@Composable
fun SpeakingVoiceSection(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()
    val model by graph.voiceModel.state.collectAsState()
    val resting by graph.tts.choice.resting.collectAsState()
    val pipeline by graph.pipeline.state.collectAsState()
    var preview by remember { mutableStateOf<Job?>(null) }

    Panel(Modifier.enter(6)) {
        PanelTitle("Speaking voice", NovaIcons.Voice)
        Hint("A natural voice made on this phone. Until it's downloaded, or if it fails, Nova speaks with Android's voice.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("On-device voice", style = MaterialTheme.typography.titleSmall, color = Nova.text)
                Text("${NovaVoiceModel.TITLE} · ${megabytes(NovaVoiceModel.totalBytes)}", style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
            }
            when (model) {
                NovaVoiceStore.State.Ready -> StatusPill("Ready", Nova.ok)
                is NovaVoiceStore.State.Downloading -> StatusPill("Downloading", Nova.accent, live = true)
                is NovaVoiceStore.State.Failed -> StatusPill("Failed", Nova.danger)
                NovaVoiceStore.State.Missing -> StatusPill("Not installed", Nova.textFaint)
            }
        }
        when (val m = model) {
            NovaVoiceStore.State.Missing ->
                NovaButton("Download (${megabytes(NovaVoiceModel.totalBytes)})", graph.voiceModel::download, tone = Tone.Tonal)
            is NovaVoiceStore.State.Downloading -> {
                LinearProgressIndicator(
                    progress = { m.fraction }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = Nova.accent, trackColor = Nova.lit, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                )
                Text("${megabytes(m.doneBytes)} of ${megabytes(m.totalBytes)}", style = MaterialTheme.typography.labelSmall, color = Nova.textDim)
                NovaButton("Cancel", graph.voiceModel::cancel, tone = Tone.Ghost)
            }
            is NovaVoiceStore.State.Failed -> {
                Text("Download failed: ${m.message}", color = Nova.danger, style = MaterialTheme.typography.bodySmall)
                NovaButton("Try again", graph.voiceModel::download, tone = Tone.Tonal)
            }
            NovaVoiceStore.State.Ready -> {
                Hairline()
                Column(Modifier.selectableGroup()) {
                    SpeakingVoice.entries.forEach { v ->
                        VoiceRow(v, v == s.speakingVoice) {
                            graph.tts.choice.reset()
                            scope.launch { graph.settings.update { it.copy(speakingVoice = v) } }
                        }
                    }
                }
                if (resting) Hint("This voice failed twice, so Nova switched to Android's voice. It tries this one again after 10 minutes, or now if you play a sample or pick a voice.", Nova.danger)
            }
        }
        val playing = preview != null
        NovaButton(
            if (playing) "Stop" else "Play sample",
            {
                if (playing) preview?.cancel() else {
                    graph.tts.choice.reset()
                    preview = scope.launch {
                        try { graph.tts.speak(SAMPLE, voice = s.speakingVoice) } finally { preview = null }
                    }
                }
            },
            tone = Tone.Tonal, icon = if (playing) NovaIcons.Stop else NovaIcons.Play,
            // Speaking now would cut off Nova's own reply, or be heard by its mic.
            enabled = playing || !pipeline.isBusy,
            disabledReason = "Wait for Nova to finish",
        )
        if (model == NovaVoiceStore.State.Ready) HoldButton(
            "Hold to delete voice",
            { preview?.cancel(); graph.scope.launch { graph.novaVoice.deleteModel() } },
            confirmTitle = "Delete speaking voice",
            confirmBody = "Frees ${megabytes(NovaVoiceModel.totalBytes)}. Nova speaks with Android's voice until you download it again.",
        )
        Hint(
            "Supertonic 3 by Supertone, under the OpenRAIL-M licence. Downloaded from Hugging Face (pinned version, checked against " +
                "its SHA-256), stored only on this phone. What Nova says is never sent anywhere to be spoken.",
            Nova.textFaint,
        )
    }
}

@Composable
private fun VoiceRow(voice: SpeakingVoice, selected: Boolean, onSelect: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.extraSmall
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Measure.Touch)
            .clip(shape)
            .focusRing(source, shape)
            .selectable(selected, source, ripple(), role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            if (selected) NovaIcons.CircleCheck else NovaIcons.Circle, null,
            tint = if (selected) Nova.text else Nova.textFaint, modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(voice.title, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
            Text(voice.description, style = MaterialTheme.typography.bodySmall, color = Nova.textDim)
        }
    }
}

private fun megabytes(bytes: Long) = "%.0f MB".format(bytes / 1_048_576.0)

/** Without "Nova": the wake word may be listening while this plays. */
private const val SAMPLE = "Hi there. Calling Shruti now. Phoenix Mall is about 25 minutes away in this traffic."
