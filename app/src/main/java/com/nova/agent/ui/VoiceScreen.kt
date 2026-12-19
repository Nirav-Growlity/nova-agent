package com.nova.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.core.AppGraph
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.settings.RecognizerAudio
import com.nova.agent.voice.speaker.MicKind
import com.nova.agent.voice.speaker.VoiceCheck
import com.nova.agent.voice.speaker.VoiceEnrollment
import com.nova.agent.voice.speaker.VoiceProfileKind
import com.nova.agent.voice.whisper.WhisperModel
import com.nova.agent.voice.whisper.WhisperModelStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Voice check (M2: enroll, test and manage voiceprints) and whisper mode (M3). */
@Composable
fun VoiceScreen(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    val voice = graph.voiceCheck
    val s by graph.settings.settings.collectAsState()
    val enrolled by voice.enrolled.collectAsState()
    val route by graph.audioModes.state.collectAsState()

    var recording by remember { mutableStateOf<VoiceProfileKind?>(null) }
    var progress by remember { mutableStateOf(VoiceEnrollment.Progress(0f)) }
    var message by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<VoiceCheck.TestOutcome?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var stale by remember { mutableStateOf(emptySet<VoiceProfileKind>()) }

    LaunchedEffect(enrolled) { stale = enrolled.filter { voice.needsReenroll(it) }.toSet() }
    // The mic may only be used while Nova is on screen (unless the service runs): stop on leave.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { job?.cancel() }

    fun enroll(kind: VoiceProfileKind) {
        message = ""
        recording = kind
        progress = VoiceEnrollment.Progress(0f)
        job = scope.launch {
            try {
                val outcome = voice.enroll(kind) { p -> scope.launch { progress = p } }
                message = when (outcome) {
                    VoiceEnrollment.Outcome.Saved -> "Saved: ${kind.title}."
                    is VoiceEnrollment.Outcome.Failed -> outcome.message
                }
            } finally {
                recording = null
                job = null
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Voice check", style = MaterialTheme.typography.titleLarge)
        Text(
            when {
                enrolled.isEmpty() -> "Off until you enroll a voiceprint. Until then Nova answers any voice, as before."
                !s.voiceCheckEnabled -> "Switched off. Nova answers any voice."
                else -> "On. Other voices are ignored silently. ${enrolled.size} of 4 voiceprints enrolled."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Check my voice", Modifier.weight(1f))
            Switch(s.voiceCheckEnabled, { v -> scope.launch { graph.settings.update { it.copy(voiceCheckEnabled = v) } } })
        }
        if (enrolled.isNotEmpty() && s.recognizerAudio == RecognizerAudio.DIRECT) {
            Notice(
                "In Direct recognizer mode only the wake word is checked, not the command after it. " +
                    "Shared mode checks commands and spoken answers too.",
                action = "Use Shared mode",
            ) { scope.launch { graph.settings.update { it.copy(recognizerAudio = RecognizerAudio.SHARED) } } }
        }

        recording?.let { kind ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Recording: ${kind.title}", style = MaterialTheme.typography.titleMedium)
                    Text(kind.instruction + " Find a quiet spot.", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("${progress.percent.toInt()}%", style = MaterialTheme.typography.bodySmall)
                    progress.hint?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                    ENROLL_SENTENCES.forEach { Text("“$it”", style = MaterialTheme.typography.bodyLarge) }
                    OutlinedButton(onClick = { job?.cancel(); message = "Cancelled." }) { Text("Cancel") }
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)

        HorizontalDivider()
        Text("Voiceprints", style = MaterialTheme.typography.titleMedium)
        VoiceProfileKind.entries.forEach { kind ->
            val headsetMissing = kind.mic == MicKind.HEADSET && route.headsetMic == null
            ProfileCard(
                kind = kind,
                enrolled = kind in enrolled,
                stale = kind in stale,
                busy = recording != null || testing,
                blockedReason = if (headsetMissing) "Connect earphones with a mic to record this one." else null,
                onEnroll = { enroll(kind) },
                onDelete = { scope.launch { voice.delete(kind); message = "Deleted: ${kind.title}." } },
            )
        }

        HorizontalDivider()
        Text("Test", style = MaterialTheme.typography.titleMedium)
        val testMic = voice.currentMic()
        Text("Say a sentence after tapping; Nova records 4 seconds on the ${testMic.label} and shows the score against each voiceprint.",
            style = MaterialTheme.typography.bodySmall)
        Button(enabled = recording == null && !testing && enrolled.any { it.mic == testMic }, onClick = {
            testing = true
            testResult = null
            job = scope.launch {
                try { testResult = voice.test(testMic) } finally { testing = false; job = null }
            }
        }) { Text(if (testing) "Listening…" else "Test my voice") }
        testResult?.let { TestResultView(it, s.speakerRejectThreshold) }

        HorizontalDivider()
        Text("Tuning", style = MaterialTheme.typography.titleMedium)
        Text("Reject below: ${"%.2f".format(s.speakerRejectThreshold)}", style = MaterialTheme.typography.bodyMedium)
        Slider(s.speakerRejectThreshold, { v -> scope.launch { graph.settings.update { it.copy(speakerRejectThreshold = v) } } },
            valueRange = 0.1f..0.6f)
        Text(
            "Scores under this are treated as someone else and ignored. Scores under 0.5 (0.8 for whispers) " +
                "only allow simple actions. Use the test above, and the Debug tab, to pick a value that never rejects you.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Voiceprints are encrypted with a key held in the Android Keystore, stay on this phone, and are never backed up.",
            style = MaterialTheme.typography.bodySmall,
        )

        HorizontalDivider()
        WhisperSection(graph)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun WhisperSection(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()
    val model by graph.whisperModels.state.collectAsState()

    Text("Whisper mode", style = MaterialTheme.typography.titleLarge)
    Text(
        "Whisper to Nova and it answers quietly: softly in your earphones, or as text only when it would use the phone " +
            "speaker. Whispered requests can only do simple things unless your voice is confirmed.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Notice whispering", Modifier.weight(1f))
        Switch(s.whisperDetection, { v -> scope.launch { graph.settings.update { it.copy(whisperDetection = v) } } })
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("On-device Whisper model", style = MaterialTheme.typography.titleSmall)
            Text(
                "${WhisperModel.TITLE}, ${mb(WhisperModel.totalBytes)}. Transcribes whispers (and the earbud button) on this phone. " +
                    "Without it, Nova still notices whispers but Android's recognizer has to understand them.",
                style = MaterialTheme.typography.bodySmall,
            )
            when (val m = model) {
                WhisperModelStore.State.Missing ->
                    Button(onClick = graph.whisperModels::download) { Text("Download (${mb(WhisperModel.totalBytes)})") }
                is WhisperModelStore.State.Downloading -> {
                    LinearProgressIndicator(progress = { m.fraction }, modifier = Modifier.fillMaxWidth())
                    Text("${mb(m.doneBytes)} of ${mb(m.totalBytes)}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = graph.whisperModels::cancel) { Text("Cancel") }
                }
                WhisperModelStore.State.Ready -> {
                    Text("Ready.", color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = {
                        scope.launch { graph.whisperStt.release(); graph.whisperModels.delete() }
                    }) { Text("Delete model") }
                }
                is WhisperModelStore.State.Failed -> {
                    Text(m.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = graph.whisperModels::download) { Text("Try again") }
                }
            }
            Text(
                "Downloaded from Hugging Face (pinned version, checked against its SHA-256), stored only on this phone.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun mb(bytes: Long) = "%.0f MB".format(bytes / 1_048_576.0)

@Composable
private fun ProfileCard(
    kind: VoiceProfileKind,
    enrolled: Boolean,
    stale: Boolean,
    busy: Boolean,
    blockedReason: String?,
    onEnroll: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(kind.title, style = MaterialTheme.typography.titleSmall)
            Text(
                when {
                    stale -> "Needs re-enrolling (can't be read, or made by an older Eagle)."
                    enrolled -> "Enrolled."
                    else -> "Not enrolled."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            blockedReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy && blockedReason == null, onClick = onEnroll) { Text(if (enrolled) "Re-enroll" else "Enroll") }
                if (enrolled) OutlinedButton(enabled = !busy, onClick = onDelete) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun TestResultView(result: VoiceCheck.TestOutcome, rejectBelow: Float) {
    when (result) {
        is VoiceCheck.TestOutcome.Failed -> Text(result.message, color = MaterialTheme.colorScheme.error)
        is VoiceCheck.TestOutcome.Done -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            result.perProfile.forEach { (kind, score) ->
                Text("${kind.title}: ${score?.let { "%.2f".format(it) } ?: "not enough voice"}")
            }
            val c = result.check
            Text(
                when {
                    !c.accepted -> "Would be ignored (below ${"%.2f".format(rejectBelow)})."
                    !c.scored -> "Not enough voice to check: simple actions only."
                    else -> "Accepted, confidence ${"%.2f".format(c.confidence)}" +
                        if (c.confidence < ActionPolicy.LOW_CONFIDENCE) " (simple actions only)." else "."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onAction) { Text(action) }
        }
    }
}

/** Varied sounds, plus the kind of commands Nova will hear. */
private val ENROLL_SENTENCES = listOf(
    "Hey Nova, navigate to Phoenix Mall in Whitefield.",
    "Open YouTube Music and play something relaxing.",
    "Call Shruti and tell her I'm running ten minutes late.",
    "What's the traffic like on the way to the office?",
    "Remind me to buy milk, bread and eggs this evening.",
    "Send a message to Rahul saying I'll be there by seven.",
    "Set an alarm for six thirty tomorrow morning.",
    "The quick brown fox jumps over the lazy dog by the river.",
)
