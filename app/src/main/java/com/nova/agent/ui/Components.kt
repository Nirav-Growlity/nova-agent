package com.nova.agent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.nova.agent.core.ChatMessage
import com.nova.agent.core.ChatRole
import com.nova.agent.pipeline.PendingPrompt
import com.nova.agent.pipeline.PromptAnswer
import kotlinx.coroutines.delay

/**
 * One line of conversation. You speak in tide-tinted bubbles on the right; Nova answers on the
 * left beside its ember mark; tool calls and policy verdicts render as monospace traces so you
 * can see what Nova actually did and why.
 */
@Composable
fun MessageRow(message: ChatMessage, modifier: Modifier = Modifier) {
    val fresh = remember(message) { System.currentTimeMillis() - message.timestamp < 2_000 }
    val m = if (fresh) modifier.enter(0) else modifier
    when (message.role) {
        ChatRole.TOOL, ChatRole.POLICY -> Trace(message, m)
        ChatRole.SYSTEM -> Text(
            message.text,
            style = MaterialTheme.typography.labelSmall,
            color = Nova.textFaint,
            modifier = m.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        ChatRole.USER -> Row(m.fillMaxWidth().padding(start = 56.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.End) {
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    Modifier
                        .clip(Bubble)
                        .background(Nova.raised)
                        .border(1.dp, Nova.line, Bubble)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) { Text(message.text, style = MaterialTheme.typography.bodyMedium, color = Nova.text) }
                message.channel?.let {
                    Text("via ${it.label}", style = MaterialTheme.typography.labelSmall, color = Nova.textFaint, modifier = Modifier.padding(top = 4.dp, end = 4.dp))
                }
            }
        }
        ChatRole.NOVA -> Row(m.fillMaxWidth().padding(start = 20.dp, end = 40.dp, top = 8.dp, bottom = 8.dp)) {
            Column(Modifier.widthIn(max = 520.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StateDot(Nova.ember)
                    Text("Nova", style = MaterialTheme.typography.labelMedium, color = Nova.textFaint)
                }
                Spacer(Modifier.size(4.dp))
                Text(message.text, style = MaterialTheme.typography.bodyLarge, color = Nova.text)
            }
        }
    }
}

private val Bubble = RoundedCornerShape(Radius.card, Radius.card, Radius.tail, Radius.card)

@Composable
private fun Trace(message: ChatMessage, modifier: Modifier) {
    val policy = message.role == ChatRole.POLICY
    val tint = Nova.textFaint
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 24.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(if (policy) NovaIcons.Scale else NovaIcons.Gear, null, tint = tint, modifier = Modifier.padding(top = 2.dp).size(12.dp))
        Text(message.text, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

/**
 * What Nova is waiting on: a yes/no confirmation (the safety gate), a short cancel window
 * before it acts, or a spoken/typed answer. Slides up from the composer; slides away when done.
 */
@Composable
fun PromptBar(prompt: PendingPrompt?, onAnswer: (PromptAnswer) -> Unit) {
    var last by remember { mutableStateOf(prompt) }
    if (prompt != null) last = prompt
    AnimatedVisibility(
        visible = prompt != null,
        enter = slideInVertically(tween(Motion.ENTER, easing = Motion.EaseOut)) { it / 4 } + fadeIn(tween(Motion.ENTER, easing = Motion.EaseOut)),
        exit = slideOutVertically(tween(Motion.exit(Motion.ENTER), easing = Motion.EaseOut)) { it / 4 } +
            fadeOut(tween(Motion.exit(Motion.ENTER), easing = Motion.EaseOut)),
    ) {
        val p = last ?: return@AnimatedVisibility
        val accent = when (p) {
            is PendingPrompt.Confirm -> Nova.ember
            is PendingPrompt.CancelWindow -> Nova.ember
            is PendingPrompt.Question -> Nova.tide
        }
        Panel(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), padding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when (p) {
                    is PendingPrompt.CancelWindow -> Countdown(p)
                    is PendingPrompt.Confirm -> IconChip(NovaIcons.Scale, 40.dp)
                    is PendingPrompt.Question -> IconChip(NovaIcons.Mic, 40.dp)
                }
                Column(Modifier.weight(1f)) {
                    Eyebrow(
                        when (p) {
                            is PendingPrompt.Confirm -> "Needs your OK"
                            is PendingPrompt.CancelWindow -> "Going ahead"
                            is PendingPrompt.Question -> "Nova asks"
                        },
                        accent,
                    )
                    Text(p.text, style = MaterialTheme.typography.titleMedium, color = Nova.text)
                }
            }
            when (p) {
                is PendingPrompt.Confirm -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NovaButton("Yes, do it", { onAnswer(PromptAnswer.Yes) }, Modifier.weight(1f), Tone.Primary, NovaIcons.Check)
                    NovaButton("No", { onAnswer(PromptAnswer.No) }, Modifier.weight(1f), Tone.Ghost, NovaIcons.Close)
                }
                is PendingPrompt.CancelWindow ->
                    NovaButton("Cancel", { onAnswer(PromptAnswer.Cancel) }, Modifier.fillMaxWidth(), Tone.Danger, NovaIcons.Close)
                is PendingPrompt.Question -> {
                    val listening by p.listening.collectAsState()
                    p.options.forEach { NovaButton(it, { onAnswer(PromptAnswer.Text(it)) }, Modifier.fillMaxWidth(), Tone.Tonal) }
                    Hint(if (listening) "Listening. Say your answer, or type it below" else "Type your answer below")
                }
            }
        }
    }
}

@Composable
private fun Countdown(p: PendingPrompt.CancelWindow) {
    val total = remember(p) { (p.deadlineMillis - System.currentTimeMillis()).coerceAtLeast(1) }
    var remaining by remember(p) { mutableLongStateOf(total) }
    LaunchedEffect(p) {
        while (remaining > 0) { delay(50); remaining = p.deadlineMillis - System.currentTimeMillis() }
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        ProgressRing(remaining.coerceAtLeast(0).toFloat() / total, Nova.ember, Modifier.size(40.dp), 3.dp)
        Text(
            "${(remaining.coerceAtLeast(0) + 999) / 1000}",
            style = MaterialTheme.typography.titleMedium,
            color = Nova.ember,
        )
    }
}
