package com.nova.agent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.core.AppGraph
import com.nova.agent.pipeline.PipelineState
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.settings.EarphoneWakeMic
import com.nova.agent.settings.RecognizerAudio
import com.nova.agent.voice.speaker.MicKind
import com.nova.agent.voice.speaker.VoiceCheck
import com.nova.agent.voice.speaker.VoiceEnrollment
import com.nova.agent.voice.speaker.VoiceProfileKind
import com.nova.agent.voice.speaker.VoiceStyle
import com.nova.agent.voice.stt.ListenModel
import com.nova.agent.voice.stt.ListenModelStore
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

    LaunchedEffect(enrolled, recording) { stale = voice.needsReenroll(enrolled) }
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
                    VoiceEnrollment.Outcome.Saved -> "Saved ${kind.title}"
                    is VoiceEnrollment.Outcome.Failed -> outcome.message
                }
            } finally {
                recording = null
                job = null
            }
        }
    }

    val on = enrolled.isNotEmpty() && s.voiceCheckEnabled
    val model by graph.listenModel.state.collectAsState()
    ScreenColumn(
        title = "Voice check",
        subtitle = when {
            enrolled.isEmpty() -> "Off until you enroll a voiceprint. Until then Nova answers any voice, as before."
            !s.voiceCheckEnabled -> "Switched off. Nova answers any voice."
            stale.isNotEmpty() -> "Needs your voice again. ${stale.size} of ${enrolled.size} voiceprints can't be used."
            else -> "On. Other voices are ignored silently. ${enrolled.size} of 4 voiceprints enrolled."
        },
        trailing = { StatusPill(if (on) "On" else "Off", if (on) Nova.ok else Nova.slate) },
    ) {
        Panel(Modifier.enter(1)) {
            if (stale.isNotEmpty()) {
                Hint(
                    "Nova has a new voice check that needs no key, and old voiceprints don't work with it. " +
                        "Re-enroll them below. On a mic without a working voiceprint, Nova only does simple things by voice.",
                    Nova.text,
                )
            }
            ToggleRow("Check my voice", s.voiceCheckEnabled, { v -> scope.launch { graph.settings.update { it.copy(voiceCheckEnabled = v) } } },
                subtitle = "Ignore commands from anyone who isn't you")
            // Voiceprints are per mic, and with Bluetooth earphones the phone's mic hears "Hey Nova".
            if (on && recording == null && !testing && s.earphoneWakeMic == EarphoneWakeMic.PHONE && enrolled.none { it.mic == MicKind.PHONE }) {
                Notice(
                    "Nova hears \"Hey Nova\" on the phone's mic, but only knows your voice on the earphone mic. " +
                        "Until you record it on the phone mic, Nova only does simple things after \"Hey Nova\".",
                    action = "Record on phone mic",
                ) { enroll(VoiceProfileKind.PHONE_NORMAL) }
            }
            if (enrolled.isNotEmpty() && s.recognizerAudio == RecognizerAudio.DIRECT && model != ListenModelStore.State.Ready) {
                Notice(
                    "In Direct recognizer mode only the wake word is checked, not the command after it. " +
                        "Shared mode checks commands and spoken answers too.",
                    action = "Use Shared mode",
                ) { scope.launch { graph.settings.update { it.copy(recognizerAudio = RecognizerAudio.SHARED) } } }
            }
        }

        AnimatedVisibility(
            recording != null,
            enter = expandVertically(tween(Motion.ENTER, easing = Motion.EaseOut)) + fadeIn(tween(Motion.ENTER, easing = Motion.EaseOut)),
            exit = shrinkVertically(tween(Motion.exit(Motion.ENTER), easing = Motion.EaseOut)) + fadeOut(tween(Motion.exit(Motion.ENTER), easing = Motion.EaseOut)),
        ) {
            var shown by remember { mutableStateOf(recording) }
            if (recording != null) shown = recording
            shown?.let { kind -> RecordingPanel(kind, progress) { job?.cancel(); message = "Cancelled" } }
        }
        AnimatedVisibility(
            message.isNotBlank(),
            enter = fadeIn(tween(Motion.QUICK, easing = Motion.EaseOut)),
            exit = fadeOut(tween(Motion.exit(Motion.QUICK), easing = Motion.EaseOut)),
        ) {
            // Pulses once each time a new result lands.
            StatusPill(message, Nova.textFaint, Modifier.successPulse(message))
        }

        Row(Modifier.padding(top = 8.dp)) {
            Text("Voiceprints", style = MaterialTheme.typography.titleMedium, color = Nova.text, modifier = Modifier.weight(1f))
            Text("${enrolled.size} of 4", style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
        }
        VoiceProfileKind.entries.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.enter(2 + row)) {
                pair.forEach { kind ->
                    val headsetMissing = kind.mic == MicKind.HEADSET && route.headsetMic == null
                    ProfileTile(
                        kind = kind,
                        enrolled = kind in enrolled,
                        stale = kind in stale,
                        busy = recording != null || testing,
                        blockedReason = if (headsetMissing) "Needs earphones with a mic" else null,
                        onEnroll = { enroll(kind) },
                        onDelete = { scope.launch { voice.delete(kind); message = "Deleted ${kind.title}" } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Panel(Modifier.enter(4)) {
            val testMic = voice.currentMic()
            PanelTitle("Test", NovaIcons.Flask)
            Hint("Tap, then say a sentence. Nova records 4 seconds on the ${testMic.label} and scores it against each voiceprint.")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                NovaButton(
                    "Test my voice",
                    onClick = {
                        testing = true
                        testResult = null
                        job = scope.launch {
                            try { testResult = voice.test(testMic) } finally { testing = false; job = null }
                        }
                    },
                    tone = Tone.Primary, icon = NovaIcons.Mic,
                    enabled = recording == null && enrolled.any { it.mic == testMic },
                    busy = testing, busyLabel = "Listening…",
                    disabledReason = when {
                        recording != null -> "Wait for the recording to finish"
                        else -> "Enroll a ${testMic.label} voiceprint first"
                    },
                )
                if (testing) LiveBars(Nova.tide, true, Modifier.size(width = 40.dp, height = 22.dp), bars = 7)
            }
            testResult?.let { TestResultView(it, s.speakerRejectThreshold) }
        }

        Panel(Modifier.enter(5)) {
            PanelTitle("Tuning", NovaIcons.Tune)
            SliderRow("Reject below", "%.2f".format(s.speakerRejectThreshold), s.speakerRejectThreshold,
                { v -> scope.launch { graph.settings.update { it.copy(speakerRejectThreshold = v) } } }, 0.1f..0.6f)
            Hint(
                "Scores under this are treated as someone else and ignored. Scores under 0.5 (0.8 for whispers) " +
                    "only allow simple actions. Use the test above, and the Trace tab, to pick a value that never rejects you.",
            )
            Hint("Voiceprints are encrypted with a key held in the Android Keystore, stay on this phone, and are never backed up.", Nova.textFaint)
        }

        SpeakingVoiceSection(graph)
        ListeningSection(graph)
        WhisperSection(graph)
    }
}

@Composable
private fun RecordingPanel(kind: VoiceProfileKind, progress: VoiceEnrollment.Progress, onCancel: () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                VoiceOrb(PipelineState.ENROLLING, 84.dp)
            }
            Column(Modifier.weight(1f)) {
                Eyebrow("Recording", Nova.tide)
                Text(kind.title, style = MaterialTheme.typography.titleLarge, color = Nova.text)
                Text("${progress.percent.toInt()}%", style = MaterialTheme.typography.labelSmall, color = Nova.tide)
            }
        }
        LinearProgressIndicator(
            progress = { progress.percent / 100f },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = Nova.tide, trackColor = Nova.lit, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
        )
        Hint(kind.instruction + " Find a quiet spot.")
        progress.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Nova.text) }
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Nova.raised).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ENROLL_SENTENCES.forEach { Text("“$it”", style = MaterialTheme.typography.bodyLarge, color = Nova.text) }
        }
        NovaButton("Cancel", onCancel, tone = Tone.Ghost, icon = NovaIcons.Close)
    }
}

@Composable
private fun WhisperSection(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()

    Panel(Modifier.enter(7)) {
        PanelTitle("Whisper mode", NovaIcons.Whisper)
        Hint(
            "Whisper to Nova and it answers quietly: softly in your earphones, or as text only when it would use the phone " +
                "speaker. Whispered requests can only do simple things unless your voice is confirmed.",
        )
        ToggleRow("Notice whispering", s.whisperDetection, { v -> scope.launch { graph.settings.update { it.copy(whisperDetection = v) } } })
    }
}

/** How Nova understands speech: its own model, and whether the user may talk over it. */
@Composable
private fun ListeningSection(graph: AppGraph) {
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()
    val model by graph.listenModel.state.collectAsState()

    Panel(Modifier.enter(6)) {
        PanelTitle("Listening", NovaIcons.Voice)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Nova's own ears", style = MaterialTheme.typography.titleSmall, color = Nova.text)
                Text("${ListenModel.TITLE} · ${mb(ListenModel.totalBytes)}", style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
            }
            when (model) {
                ListenModelStore.State.Ready -> StatusPill("Ready", Nova.ok)
                is ListenModelStore.State.Downloading -> StatusPill("Downloading", Nova.accent, live = true)
                is ListenModelStore.State.Failed -> StatusPill("Failed", Nova.danger)
                ListenModelStore.State.Missing -> StatusPill("Not installed", Nova.textFaint)
            }
        }
        Hint(
            "Understands Indian and American English, whispers too, on this phone and without internet. " +
                "Without it, Android's recognizer has to do it.",
        )
        when (val m = model) {
            ListenModelStore.State.Missing ->
                NovaButton("Download (${mb(ListenModel.totalBytes)})", graph.listenModel::download, tone = Tone.Tonal)
            is ListenModelStore.State.Downloading -> {
                LinearProgressIndicator(
                    progress = { m.fraction }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    color = Nova.accent, trackColor = Nova.lit, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                )
                Text("${mb(m.doneBytes)} of ${mb(m.totalBytes)}", style = MaterialTheme.typography.labelSmall, color = Nova.textDim)
                NovaButton("Cancel", graph.listenModel::cancel, tone = Tone.Ghost)
            }
            ListenModelStore.State.Ready ->
                HoldButton(
                    "Hold to delete model",
                    { scope.launch { graph.ownStt.deleteModel() } },
                    confirmTitle = "Delete speech model",
                    confirmBody = "Frees ${mb(ListenModel.totalBytes)}. Android's recognizer listens instead until you download it again, and you can't talk over Nova.",
                )
            is ListenModelStore.State.Failed -> {
                Text("Download failed: ${m.message}", color = Nova.danger, style = MaterialTheme.typography.bodySmall)
                NovaButton("Try again", graph.listenModel::download, tone = Tone.Tonal)
            }
        }
        Hint("Downloaded from Hugging Face (pinned version, checked against its SHA-256), stored only on this phone.", Nova.textFaint)
        Hairline()
        ToggleRow("Talk over Nova", s.talkOver, { v -> scope.launch { graph.settings.update { it.copy(talkOver = v) } } },
            subtitle = "With earphones: start talking and Nova stops and listens. A press or \"Hey Nova\" always interrupts.")
    }
}

private fun mb(bytes: Long) = "%.0f MB".format(bytes / 1_048_576.0)

@Composable
private fun ProfileTile(
    kind: VoiceProfileKind,
    enrolled: Boolean,
    stale: Boolean,
    busy: Boolean,
    blockedReason: String?,
    onEnroll: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = when {
        stale -> Nova.textDim
        enrolled -> Nova.ok
        else -> Nova.textFaint
    }
    Panel(modifier, padding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(if (kind.mic == MicKind.HEADSET) NovaIcons.Headphones else NovaIcons.Phone)
            Spacer(Modifier.weight(1f))
            if (kind.style == VoiceStyle.WHISPER) Icon(NovaIcons.Whisper, "Whisper", tint = Nova.textFaint, modifier = Modifier.size(18.dp))
        }
        Column {
            Text(if (kind.mic == MicKind.HEADSET) "Earphones" else "Phone mic", style = MaterialTheme.typography.titleMedium, color = Nova.text)
            Text(if (kind.style == VoiceStyle.WHISPER) "Whisper" else "Normal voice", style = MaterialTheme.typography.bodySmall, color = Nova.textDim)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StateDot(tint)
            Text(
                when {
                    stale -> "Re-enroll needed"
                    enrolled -> "Enrolled"
                    else -> "Not enrolled"
                },
                style = MaterialTheme.typography.labelSmall, color = Nova.textDim,
            )
        }
        blockedReason?.let { Hint(it, Nova.textFaint) }
        NovaButton(
            if (enrolled) "Re-enroll" else "Enroll", onEnroll, Modifier.fillMaxWidth(),
            tone = Tone.Tonal, enabled = !busy && blockedReason == null,
            // blockedReason is already shown above; only explain the busy case here.
            disabledReason = if (busy && blockedReason == null) "Finish the current recording first" else null,
        )
        // Deleting a voiceprint can't be undone (you'd have to record it again), so it's a hold.
        if (enrolled) HoldButton(
            "Hold to delete", onDelete, Modifier.fillMaxWidth(), enabled = !busy,
            confirmTitle = "Delete ${kind.title}",
            confirmBody = "Nova forgets this voiceprint. You'd need to record it again.",
        )
    }
}

@Composable
private fun TestResultView(result: VoiceCheck.TestOutcome, rejectBelow: Float) {
    when (result) {
        is VoiceCheck.TestOutcome.Failed -> Text("Test failed: ${result.message}", color = Nova.danger, style = MaterialTheme.typography.bodyMedium)
        is VoiceCheck.TestOutcome.Done -> Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.enter(0)) {
            result.perProfile.forEach { (kind, score) -> ScoreBar(kind.title, score, rejectBelow) }
            val c = result.check
            val (text, color) = when {
                !c.accepted -> "Would be ignored (below ${"%.2f".format(rejectBelow)})" to Nova.danger
                !c.scored -> "Not enough voice to check, simple actions only" to Nova.textFaint
                else -> ("Accepted, confidence ${"%.2f".format(c.confidence)}" +
                    if (c.confidence < ActionPolicy.LOW_CONFIDENCE) " (simple actions only)" else "") to Nova.ok
            }
            StatusPill(text, color)
        }
    }
}

/** Score against one voiceprint, with the reject threshold marked on the track. */
@Composable
private fun ScoreBar(label: String, score: Float?, rejectBelow: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Nova.textDim, modifier = Modifier.weight(1f))
            Text(score?.let { "%.2f".format(it) } ?: "not enough voice", style = MaterialTheme.typography.labelSmall,
                color = if (score == null) Nova.textFaint else if (score < rejectBelow) Nova.danger else Nova.text)
        }
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(8.dp)) {
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
            drawRoundRect(Nova.lit, cornerRadius = r)
            score?.let {
                drawRoundRect(
                    if (it < rejectBelow) Nova.danger else Nova.textDim,
                    size = androidx.compose.ui.geometry.Size(size.width * it.coerceIn(0f, 1f), size.height), cornerRadius = r,
                )
            }
            val x = size.width * rejectBelow
            drawLine(Nova.accent, androidx.compose.ui.geometry.Offset(x, -2f), androidx.compose.ui.geometry.Offset(x, size.height + 2f), 2f)
        }
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Nova.raised)
            .border(1.dp, Nova.line, MaterialTheme.shapes.medium).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = Nova.text)
        NovaButton(action, onAction, tone = Tone.Tonal)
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
