package com.nova.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.core.ChatRole
import com.nova.agent.core.InputChannel

/**
 * The floating card used by the widget "Type" button, QS tile, share target, notification
 * actions and push-to-talk. Tapping outside dismisses it.
 */
@Composable
fun NovaSheet(
    graph: AppGraph,
    channel: InputChannel,
    showInput: Boolean,
    openedAt: Long,
    shared: String? = null,
    onDismiss: () -> Unit,
) {
    val state by graph.pipeline.state.collectAsState()
    val partial by graph.pipeline.partialTranscript.collectAsState()
    val prompt by graph.pipeline.prompts.pending.collectAsState()
    val messages by graph.conversation.messages.collectAsState()
    val recent = messages.filter { it.timestamp >= openedAt && it.role != ChatRole.TOOL }.takeLast(6)
    var text by rememberSaveable { mutableStateOf("") }
    var sharedText by remember { mutableStateOf(shared) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun send() {
        if (text.isBlank() && sharedText == null) return
        graph.pipeline.submitText(text, channel, sharedText)
        text = ""
        sharedText = null
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .imePadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Nova · ${state.label}", style = MaterialTheme.typography.titleMedium)
                if (partial.isNotBlank() && state.isBusy) {
                    Text("“$partial”", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    recent.forEach { MessageRow(it) }
                }
                PromptBar(prompt) { graph.pipeline.prompts.answer(it) }
                sharedText?.let {
                    Text("Shared: ${it.take(160)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
                }
                if (showInput) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            placeholder = { Text(if (sharedText != null) "What should I do with this?" else "Tell Nova…") },
                            modifier = Modifier.weight(1f).focusRequester(focus),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { send() }),
                        )
                        Button(onClick = { send() }) { Text("Send") }
                    }
                    LaunchedEffect(Unit) {
                        focus.requestFocus()
                        keyboard?.show()
                    }
                }
            }
        }
    }
}
