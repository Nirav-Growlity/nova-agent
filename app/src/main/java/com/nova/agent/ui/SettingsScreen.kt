package com.nova.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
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
fun SettingsScreen(graph: AppGraph, openChat: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    BackHandler(enabled = page != SettingsPage.MAIN) { page = SettingsPage.MAIN }
    when (page) {
        SettingsPage.MAIN -> SettingsMain(graph) { page = it }
        SettingsPage.MEMORY -> MemoryScreen(graph, onBack = { page = SettingsPage.MAIN })
        SettingsPage.ROUTINES -> RoutinesScreen(graph, onBack = { page = SettingsPage.MAIN }, onRun = { r ->
            // Runs on the chat channel, so its confirmations appear in the chat.
            graph.pipeline.runRoutineNow(r.id, r.name)
            page = SettingsPage.MAIN
            openChat()
        })
    }
}

private enum class SettingsPage { MAIN, MEMORY, ROUTINES }

@Composable
private fun SettingsMain(graph: AppGraph, open: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by graph.settings.settings.collectAsState()
    val wake by graph.pipeline.wakeStatus.collectAsState()
    var testResult by remember { mutableStateOf("") }
    fun update(f: (NovaSettings) -> NovaSettings) = scope.launch { graph.settings.update(f) }

    ScreenColumn(title = "Settings") {
        Panel(Modifier.enter(1)) {
            PanelTitle("Keys", NovaIcons.Key)
            SecretField(graph, Secret.CLAUDE_API_KEY, "Claude API key")
            SecretField(graph, Secret.PICOVOICE_ACCESS_KEY, "Picovoice AccessKey")
            Hint("Keys are encrypted with a key held in the Android Keystore and never leave this phone except to call their own service.", Nova.textFaint)
        }

        Panel(Modifier.enter(2)) {
            PanelTitle("Audio", NovaIcons.Headphones)
            Eyebrow("Mode")
            Segmented(ModeOverride.entries, s.modeOverride, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, { v -> update { it.copy(modeOverride = v) } })
            Eyebrow("Wake-word mic with Bluetooth earphones")
            Segmented(EarphoneWakeMic.entries, s.earphoneWakeMic, {
                if (it == EarphoneWakeMic.HEADSET) "Headset mic" else "Phone mic"
            }, { v -> update { it.copy(earphoneWakeMic = v) } })
            Hint(if (s.earphoneWakeMic == EarphoneWakeMic.HEADSET) "Music drops to call quality while Nova listens" else "Music is unaffected, Nova listens on the phone")
            Eyebrow("Recognizer audio")
            Segmented(RecognizerAudio.entries, s.recognizerAudio, {
                if (it == RecognizerAudio.DIRECT) "Direct" else "Shared"
            }, { v -> update { it.copy(recognizerAudio = v) } })
            Hint(if (s.recognizerAudio == RecognizerAudio.DIRECT) "Hands the mic to Android's recognizer" else "Experimental. No clipped first words, and voice check covers commands too")
        }

        Panel(Modifier.enter(3)) {
            PanelTitle("Listening and speech", NovaIcons.Voice)
            SliderRow("Wake sensitivity, earphones", "%.2f".format(s.earphoneSensitivity), s.earphoneSensitivity,
                { v -> update { it.copy(earphoneSensitivity = v) } }, 0.1f..0.95f)
            SliderRow("Wake sensitivity, phone", "%.2f".format(s.phoneSensitivity), s.phoneSensitivity,
                { v -> update { it.copy(phoneSensitivity = v) } }, 0.1f..0.95f)
            SliderRow("Speaker volume, phone", "${(s.phoneTtsVolume * 100).toInt()}%", s.phoneTtsVolume,
                { v -> update { it.copy(phoneTtsVolume = v) } }, 0.2f..1f)
            Hairline()
            ToggleRow("Speak replies to typed commands", s.speakTextRepliesInEarphone, { v -> update { it.copy(speakTextRepliesInEarphone = v) } }, subtitle = "In earphone mode")
            ToggleRow("Speak replies to typed commands", s.speakTextRepliesInPhone, { v -> update { it.copy(speakTextRepliesInPhone = v) } }, subtitle = "In phone mode")
        }

        Panel(Modifier.enter(4)) {
            PanelTitle("Saved places", NovaIcons.Pin)
            var places by remember(s.savedPlaces) { mutableStateOf(s.savedPlaces) }
            NovaField(places, { places = it }, "Home = 12 MG Road, Bengaluru\nOffice = Embassy Tech Village, Bellandur",
                singleLine = false, minLines = 3, imeAction = ImeAction.Default)
            NovaButton("Save places", { update { it.copy(savedPlaces = places) } }, tone = Tone.Tonal, enabled = places != s.savedPlaces)
        }

        Panel(Modifier.enter(5)) {
            val facts by graph.memory.all.collectAsState()
            val routines by graph.routines.all.collectAsState()
            PanelTitle("Memory and routines", NovaIcons.Layers)
            Hint("Facts Nova remembers about you and the routines you run by name. Both are stored encrypted on this phone only.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NovaButton("Memory · ${facts.size}", { open(SettingsPage.MEMORY) }, tone = Tone.Tonal, icon = NovaIcons.Arrow)
                NovaButton("Routines · ${routines.size}", { open(SettingsPage.ROUTINES) }, tone = Tone.Tonal, icon = NovaIcons.Arrow)
            }
        }

        Panel(Modifier.enter(6)) {
            val learned by graph.corrections.all.collectAsState()
            var learnedError by remember { mutableStateOf<String?>(null) }
            PanelTitle("Learned names", NovaIcons.Brain)
            Hint("Names Nova got wrong and you corrected (\"no, I said Shruti\"). Stored encrypted on this phone only.")
            learnedError?.let { Hint(it, Nova.danger) }
            if (learned.isEmpty()) Text("None yet. Correct Nova out loud and it remembers.", style = MaterialTheme.typography.bodyMedium, color = Nova.textFaint)
            learned.asReversed().forEach { c ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("\"${c.heard}\"  →  ${c.meant}", style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                        Text(c.kind.name.lowercase(), style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
                    }
                    NovaButton("Forget", {
                        scope.launch {
                            learnedError = runCatching { graph.corrections.remove(c) }.exceptionOrNull()?.let { it.message ?: "Couldn't forget that name." }
                        }
                    }, tone = Tone.Ghost)
                }
            }
        }

        Panel(Modifier.enter(7)) {
            PanelTitle("Tests", NovaIcons.Flask)
            Text("Wake word: ${PorcupineWakeWord.describeKeyword(context)}", style = MaterialTheme.typography.labelSmall, color = Nova.textDim)
            Text("Status: $wake", style = MaterialTheme.typography.labelSmall, color = Nova.textDim)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NovaButton("Test Claude", { testResult = "Calling Claude…"; scope.launch { testResult = graph.agent.ping() } }, tone = Tone.Tonal, icon = NovaIcons.Spark)
                NovaButton("Test voice", { scope.launch { graph.tts.speak("Hi, I'm Nova. This is how I sound.") } }, tone = Tone.Tonal, icon = NovaIcons.Voice)
                NovaButton("Test mic", { graph.pipeline.pushToTalk() }, tone = Tone.Tonal, icon = NovaIcons.Mic)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NovaButton("Start listening", { VoiceService.setListening(context, true) }, tone = Tone.Primary, icon = NovaIcons.Play)
                NovaButton("Stop listening", { VoiceService.setListening(context, false) }, tone = Tone.Ghost, icon = NovaIcons.Stop)
                NovaButton("Reset chat", { graph.agent.resetConversation(); graph.conversation.clear(); testResult = "Conversation cleared" }, tone = Tone.Danger, icon = NovaIcons.Trash)
            }
            if (testResult.isNotBlank()) StatusPill(testResult, Nova.textFaint)
        }
    }
}

@Composable
private fun SecretField(graph: AppGraph, secret: Secret, label: String) {
    val scope = rememberCoroutineScope()
    val isSet by graph.secrets.isSet(secret).collectAsState(initial = false)
    var value by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NovaField(
            value, { value = it },
            placeholder = if (isSet) "Saved · paste to replace" else "Paste key",
            label = if (isSet) "$label · saved" else label,
            modifier = Modifier.weight(1f),
            visual = PasswordVisualTransformation(),
        )
        NovaButton("Save", {
            val v = value; value = ""
            scope.launch { graph.secrets.put(secret, v) }
        }, Modifier.height(56.dp), tone = Tone.Tonal, enabled = value.isNotBlank())
    }
}
