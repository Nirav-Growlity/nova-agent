package com.nova.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.core.InputChannel

@Composable
fun ChatScreen(graph: AppGraph) {
    val messages by graph.conversation.messages.collectAsState()
    val state by graph.pipeline.state.collectAsState()
    val route by graph.audioModes.state.collectAsState()
    val wake by graph.pipeline.wakeStatus.collectAsState()
    val partial by graph.pipeline.partialTranscript.collectAsState()
    val prompt by graph.pipeline.prompts.pending.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()

    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.lastIndex) }

    fun send() {
        if (text.isNotBlank()) graph.pipeline.submitText(text, InputChannel.CHAT)
        text = ""
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("${route.describe()} · ${state.label}", style = MaterialTheme.typography.titleSmall)
            Text(wake, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (partial.isNotBlank() && state.isBusy) Text("“$partial”", color = MaterialTheme.colorScheme.primary)
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(messages) { MessageRow(it) }
        }
        PromptBar(prompt) { graph.pipeline.prompts.answer(it) }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { graph.pipeline.pushToTalk() }) { Text("Talk") }
            OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("navigate to… / open…") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            Button(onClick = { send() }) { Text("Send") }
        }
    }
}
