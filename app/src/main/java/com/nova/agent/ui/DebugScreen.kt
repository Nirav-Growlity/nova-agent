package com.nova.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    val time = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Trace", style = MaterialTheme.typography.displaySmall, color = Nova.text)
                Text("${events.size} events, newest first", style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
            }
            NovaButton("Clear", { graph.log.clear() }, tone = Tone.Ghost, enabled = events.isNotEmpty())
        }
        if (events.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                IconChip(NovaIcons.Trace, 48.dp)
                Text("Nothing yet", style = MaterialTheme.typography.titleLarge, color = Nova.text, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                Text("Transcripts, tool calls, policy verdicts and latencies show up here as Nova works",
                    style = MaterialTheme.typography.bodySmall, color = Nova.textDim, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                // Key = position in the log (oldest = 0), so new events slide in on top without reusing keys.
                itemsIndexed(events.asReversed(), key = { i, _ -> events.size - 1 - i }) { _, e ->
                    val c = color(e)
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).animateItem()) {
                        // Timeline rail with a node per event.
                        Box(Modifier.width(16.dp).fillMaxHeight()) {
                            Box(Modifier.align(Alignment.TopCenter).width(1.dp).fillMaxHeight().background(Nova.line))
                            Box(Modifier.align(Alignment.TopCenter).padding(top = 16.dp).size(8.dp).clip(CircleShape).background(c))
                        }
                        Column(
                            Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp).fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp)).background(Nova.surface)
                                .border(1.dp, Nova.line, RoundedCornerShape(12.dp)).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title(e), style = MaterialTheme.typography.labelMedium, color = Nova.text, modifier = Modifier.weight(1f))
                                Text(time.format(Date(e.timestamp)), style = MaterialTheme.typography.labelSmall, color = Nova.textFaint)
                            }
                            Text(detail(e), style = MaterialTheme.typography.labelSmall.copy(fontFamily = Mono), color = Nova.textDim)
                        }
                    }
                }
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

private fun color(e: NovaEvent) = when (e) {
    is NovaEvent.Error -> Nova.danger
    is NovaEvent.Policy -> Nova.ok
    is NovaEvent.Stage -> Nova.textFaint
    is NovaEvent.Transcript, is NovaEvent.Speaker, is NovaEvent.Whisper -> Nova.tide
    is NovaEvent.ToolCall, is NovaEvent.ToolResult, is NovaEvent.Claude, is NovaEvent.Launch -> Nova.ember
    else -> Nova.textDim
}
