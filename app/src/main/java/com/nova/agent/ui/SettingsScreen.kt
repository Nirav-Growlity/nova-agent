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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.security.Secret
import com.nova.agent.service.VoiceService
import com.nova.agent.settings.EarphoneWakeMic
import com.nova.agent.settings.ModeOverride
import com.nova.agent.settings.NovaSettings
import com.nova.agent.settings.RecognizerAudio
import com.nova.agent.voice.wake.PorcupineWakeWord
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()
    val wake by graph.pipeline.wakeStatus.collectAsState()
    var testResult by remember { mutableStateOf("") }
    fun update(f: (NovaSettings) -> NovaSettings) = scope.launch { graph.settings.update(f) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Keys")
        SecretField(graph, Secret.CLAUDE_API_KEY, "Claude API key")
        SecretField(graph, Secret.PICOVOICE_ACCESS_KEY, "Picovoice AccessKey")
        Text("Keys are encrypted with a key held in the Android Keystore and never leave this phone except to call their own service.",
            style = MaterialTheme.typography.bodySmall)

        HorizontalDivider()
        Section("Audio mode")
        Choice(ModeOverride.entries, s.modeOverride, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) { v -> update { it.copy(modeOverride = v) } }
        Text("Wake-word mic in Earphone mode (Bluetooth):", style = MaterialTheme.typography.bodyMedium)
        Choice(EarphoneWakeMic.entries, s.earphoneWakeMic, {
            if (it == EarphoneWakeMic.HEADSET) "Headset (music drops to call quality)" else "Phone mic (music unaffected)"
        }) { v -> update { it.copy(earphoneWakeMic = v) } }
        Text("Recognizer audio:", style = MaterialTheme.typography.bodyMedium)
        Choice(RecognizerAudio.entries, s.recognizerAudio, {
            if (it == RecognizerAudio.DIRECT) "Direct (hand mic to recognizer)" else "Shared (experimental, no clipped words)"
        }) { v -> update { it.copy(recognizerAudio = v) } }

        Labeled("Wake sensitivity, Earphone mode: ${"%.2f".format(s.earphoneSensitivity)}") {
            Slider(s.earphoneSensitivity, { v -> update { it.copy(earphoneSensitivity = v) } }, valueRange = 0.1f..0.95f)
        }
        Labeled("Wake sensitivity, Phone mode: ${"%.2f".format(s.phoneSensitivity)}") {
            Slider(s.phoneSensitivity, { v -> update { it.copy(phoneSensitivity = v) } }, valueRange = 0.1f..0.95f)
        }
        Labeled("Speaker volume in Phone mode: ${(s.phoneTtsVolume * 100).toInt()}%") {
            Slider(s.phoneTtsVolume, { v -> update { it.copy(phoneTtsVolume = v) } }, valueRange = 0.2f..1f)
        }
        Toggle("Speak replies to typed commands in Earphone mode", s.speakTextRepliesInEarphone) { v -> update { it.copy(speakTextRepliesInEarphone = v) } }
        Toggle("Speak replies to typed commands in Phone mode", s.speakTextRepliesInPhone) { v -> update { it.copy(speakTextRepliesInPhone = v) } }

        HorizontalDivider()
        Section("Saved places")
        var places by remember(s.savedPlaces) { mutableStateOf(s.savedPlaces) }
        OutlinedTextField(places, { places = it }, Modifier.fillMaxWidth(), minLines = 3,
            placeholder = { Text("Home = 12 MG Road, Bengaluru\nOffice = Embassy Tech Village, Bellandur") })
        OutlinedButton(onClick = { update { it.copy(savedPlaces = places) } }) { Text("Save places") }

        HorizontalDivider()
        Section("Learned names")
        val learned by graph.corrections.all.collectAsState()
        Text(
            "Names Nova got wrong and you corrected (\"no, I said Shruti\"). Stored encrypted on this phone only.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (learned.isEmpty()) Text("None yet.", style = MaterialTheme.typography.bodyMedium)
        learned.asReversed().forEach { c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "\"${c.heard}\" → ${c.meant} (${c.kind.name.lowercase()})",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { scope.launch { graph.corrections.remove(c) } }) { Text("Forget") }
            }
        }

        HorizontalDivider()
        Section("Tests")
        Text("Wake word: ${PorcupineWakeWord.describeKeyword(context)}", style = MaterialTheme.typography.bodySmall)
        Text("Status: $wake", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { testResult = "Calling Claude…"; scope.launch { testResult = graph.agent.ping() } }) { Text("Test Claude") }
            Button(onClick = { scope.launch { graph.tts.speak("Hi, I'm Nova. This is how I sound.") } }) { Text("Test voice") }
            Button(onClick = { graph.pipeline.pushToTalk() }) { Text("Test mic") }
            OutlinedButton(onClick = { VoiceService.setListening(context, true) }) { Text("Start listening") }
            OutlinedButton(onClick = { VoiceService.setListening(context, false) }) { Text("Stop listening") }
            OutlinedButton(onClick = { graph.agent.resetConversation(); graph.conversation.clear(); testResult = "Conversation cleared" }) { Text("Reset chat") }
        }
        if (testResult.isNotBlank()) Text(testResult, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SecretField(graph: AppGraph, secret: Secret, label: String) {
    val scope = rememberCoroutineScope()
    val isSet by graph.secrets.isSet(secret).collectAsState(initial = false)
    var value by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value, onValueChange = { value = it }, modifier = Modifier.weight(1f), singleLine = true,
            label = { Text(if (isSet) "$label (saved ✓)" else label) },
            placeholder = { Text(if (isSet) "Paste to replace" else "Paste key") },
            visualTransformation = PasswordVisualTransformation(),
        )
        Button(enabled = value.isNotBlank(), onClick = {
            val v = value; value = ""
            scope.launch { graph.secrets.put(secret, v) }
        }) { Text("Save") }
    }
}

@Composable private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleMedium)

@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) {
    Column { Text(label, style = MaterialTheme.typography.bodyMedium); content() }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onChange)
    }
}

@Composable
private fun <T> Choice(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { FilterChip(selected = it == selected, onClick = { onSelect(it) }, label = { Text(label(it)) }) }
    }
}
