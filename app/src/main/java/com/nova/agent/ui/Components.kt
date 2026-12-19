package com.nova.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.agent.core.ChatMessage
import com.nova.agent.core.ChatRole
import com.nova.agent.pipeline.PendingPrompt
import com.nova.agent.pipeline.PromptAnswer
import kotlinx.coroutines.delay

/** One line of conversation. Tool calls and policy decisions render as small monospace notes. */
@Composable
fun MessageRow(message: ChatMessage) {
    when (message.role) {
        ChatRole.TOOL, ChatRole.POLICY, ChatRole.SYSTEM -> Text(
            text = (if (message.role == ChatRole.POLICY) "⚖ " else "⚙ ") + message.text,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )
        else -> {
            val mine = message.role == ChatRole.USER
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                Box(
                    Modifier
                        .widthIn(max = 300.dp)
                        .background(
                            if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(16.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Column {
                        Text(message.text, style = MaterialTheme.typography.bodyMedium)
                        message.channel?.let {
                            Text(it.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** Buttons for whatever Nova is waiting on (question / confirmation / cancel window). */
@Composable
fun PromptBar(prompt: PendingPrompt?, onAnswer: (PromptAnswer) -> Unit) {
    if (prompt == null) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(8.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(prompt.text, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                when (prompt) {
                    is PendingPrompt.Confirm -> {
                        Button(onClick = { onAnswer(PromptAnswer.Yes) }) { Text("Yes") }
                        OutlinedButton(onClick = { onAnswer(PromptAnswer.No) }) { Text("No") }
                    }
                    is PendingPrompt.CancelWindow -> {
                        var remaining by remember(prompt) { mutableLongStateOf(prompt.deadlineMillis - System.currentTimeMillis()) }
                        LaunchedEffect(prompt) {
                            while (remaining > 0) { delay(100); remaining = prompt.deadlineMillis - System.currentTimeMillis() }
                        }
                        Button(onClick = { onAnswer(PromptAnswer.Cancel) }) {
                            Text("Cancel (${(remaining.coerceAtLeast(0) + 999) / 1000})")
                        }
                    }
                    is PendingPrompt.Question -> Text("Type or say your answer", fontSize = 12.sp)
                }
            }
        }
    }
}
