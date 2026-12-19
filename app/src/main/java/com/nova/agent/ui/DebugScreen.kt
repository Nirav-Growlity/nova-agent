package com.nova.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.nova.agent.core.AppGraph
import com.nova.agent.core.NovaEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Transcripts (all N-best), channel, mode, mic/output, Claude calls, policy decisions, latency. */
@Composable
fun DebugScreen(graph: AppGraph) {
    val events by graph.log.events.collectAsState()
    val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp)) {
            Text("${events.size} events, newest first", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { graph.log.clear() }) { Text("Clear") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(events.asReversed()) { e ->
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(time.format(Date(e.timestamp)) + "  " + title(e), style = MaterialTheme.typography.labelMedium, color = color(e))
                    Text(detail(e), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
                HorizontalDivider()
            }
        }
    }
}

private fun title(e: NovaEvent) = when (e) {
    is NovaEvent.Transcript -> "TRANSCRIPT (${e.engine})"
    is NovaEvent.Channel -> "CHANNEL"
    is NovaEvent.AudioRoute -> "AUDIO ROUTE"
    is NovaEvent.ToolCall -> "TOOL CALL"
    is NovaEvent.ToolResult -> if (e.isError) "TOOL RESULT (error)" else "TOOL RESULT"
    is NovaEvent.Policy -> "POLICY"
    is NovaEvent.Stage -> "LATENCY"
    is NovaEvent.Claude -> "CLAUDE"
    is NovaEvent.Launch -> "LAUNCH"
    is NovaEvent.Speaker -> "VOICE CHECK (${e.segment})"
    is NovaEvent.Whisper -> "WHISPER? (${e.source})"
    is NovaEvent.Info -> "INFO"
    is NovaEvent.Error -> "ERROR"
}

private fun detail(e: NovaEvent) = when (e) {
    is NovaEvent.Transcript -> e.hypotheses.mapIndexed { i, h ->
        val c = e.confidences.getOrNull(i)?.takeIf { it >= 0 }?.let { " (%.2f)".format(it) } ?: ""
        "${i + 1}. $h$c"
    }.joinToString("\n")
    is NovaEvent.Channel -> "${e.channel.label} · ${e.audioMode} mode · locked=${e.locked}"
    is NovaEvent.AudioRoute -> "mic: ${e.mic}\nout: ${e.output}\n${e.note}"
    is NovaEvent.ToolCall -> "${e.name}(${e.input})"
    is NovaEvent.ToolResult -> "${e.name} → ${e.result}"
    is NovaEvent.Policy -> "${e.decision}: ${e.action}\n${e.reason}"
    is NovaEvent.Stage -> "${e.stage}: ${e.millis} ms"
    is NovaEvent.Claude -> "stop=${e.stopReason} in=${e.inputTokens} out=${e.outputTokens} cacheRead=${e.cacheRead} cacheWrite=${e.cacheWrite}"
    is NovaEvent.Launch -> "${e.target} via ${e.path}\n${e.detail}"
    is NovaEvent.Speaker -> "${e.decision} · ${e.mic} · score ${e.score?.let { "%.2f".format(it) } ?: "n/a"} · confidence ${"%.2f".format(e.confidence)}\n${e.detail}"
    is NovaEvent.Whisper -> "${if (e.isWhisper) "whisper" else "normal voice"} · ${e.detail}"
    is NovaEvent.Info -> e.message
    is NovaEvent.Error -> e.message
}

@Composable
private fun color(e: NovaEvent) = when (e) {
    is NovaEvent.Error -> MaterialTheme.colorScheme.error
    is NovaEvent.Policy -> Color(0xFF8E44AD)
    is NovaEvent.Stage -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.primary
}
