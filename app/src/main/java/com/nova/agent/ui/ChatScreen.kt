package com.nova.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nova.agent.audio.AudioMode
import com.nova.agent.core.AppGraph
import com.nova.agent.core.InputChannel
import com.nova.agent.pipeline.PipelineState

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

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        TopStrip(route.mode, route.describe(), state)

        AnimatedContent(
            targetState = messages.isEmpty(),
            transitionSpec = { (fadeIn(tween(400, easing = NovaEase)) + scaleIn(tween(400, easing = NovaEase), initialScale = 0.98f)) togetherWith fadeOut(tween(200)) },
            modifier = Modifier.weight(1f),
            label = "chatBody",
        ) { empty ->
            if (empty) {
                Hero(state, wake) { text = it }
            } else {
                Column(Modifier.fillMaxSize()) {
                    CompactStatus(state, wake)
                    LazyColumn(
                        state = list,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                    ) {
                        // Messages only append, so the index is a stable, collision-free key.
                        itemsIndexed(messages, key = { i, _ -> i }) { _, m ->
                            MessageRow(m, Modifier.animateItem())
                        }
                    }
                }
            }
        }

        LiveCaption(partial.takeIf { it.isNotBlank() && state.isBusy })
        PromptBar(prompt) { graph.pipeline.prompts.answer(it) }
        Composer(
            text = text,
            onText = { text = it },
            onSend = ::send,
            onTalk = { graph.pipeline.pushToTalk() },
            hearing = state == PipelineState.TRANSCRIBING,
        )
    }
}

@Composable
private fun TopStrip(mode: AudioMode, route: String, state: PipelineState) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.weight(1f, fill = false).clip(RoundedCornerShape(8.dp)).background(Nova.raised)
                .border(1.dp, Nova.line, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(if (mode == AudioMode.EARPHONE) NovaIcons.Headphones else NovaIcons.Phone, null, tint = Nova.textFaint, modifier = Modifier.size(16.dp))
            Text(route, style = MaterialTheme.typography.labelMedium, color = Nova.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.weight(1f))
        AnimatedContent(state, transitionSpec = { fadeIn(tween(200, easing = NovaEase)) togetherWith fadeOut(tween(120)) }, label = "statePill") { s ->
            StatusPill(s.label, s.accent(), live = s != PipelineState.STOPPED)
        }
    }
}

/** Empty conversation: the orb takes the stage. */
@Composable
private fun Hero(state: PipelineState, wake: String, onSuggest: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VoiceOrb(state, 240.dp, Modifier.enter(0))
        Spacer(Modifier.height(12.dp))
        Text(
            when (state) {
                PipelineState.STOPPED -> "Nova is resting"
                PipelineState.IDLE_LISTENING -> "Say “Hey Nova”"
                PipelineState.TRANSCRIBING, PipelineState.FOLLOW_UP -> "I’m listening"
                PipelineState.VERIFYING -> "Checking it’s you"
                PipelineState.THINKING -> "Thinking it through"
                PipelineState.ACTING -> "On it"
                PipelineState.SPEAKING -> "Speaking"
                PipelineState.ENROLLING -> "Learning your voice"
            },
            style = MaterialTheme.typography.headlineMedium,
            color = Nova.text,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp).enter(1),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (state == PipelineState.STOPPED) "Wake word is off. Type, or tap the mic to talk" else wake,
            style = MaterialTheme.typography.bodyMedium,
            color = Nova.textDim,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp).enter(2),
        )
        Spacer(Modifier.height(32.dp))
        Eyebrow("Try saying")
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp).enter(3),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SUGGESTIONS.forEach { s ->
                SuggestionChip(
                    onClick = { onSuggest(s) },
                    label = { Text(s, style = MaterialTheme.typography.labelLarge) },
                    shape = MaterialTheme.shapes.small,
                    colors = SuggestionChipDefaults.suggestionChipColors(containerColor = Nova.surface, labelColor = Nova.textDim),
                    border = SuggestionChipDefaults.suggestionChipBorder(enabled = true, borderColor = Nova.line),
                )
            }
        }
    }
}

/** Conversation in progress: a small orb keeps the state visible without stealing space. */
@Composable
private fun CompactStatus(state: PipelineState, wake: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VoiceOrb(state, 64.dp)
        Column(Modifier.weight(1f)) {
            Text(state.label, style = MaterialTheme.typography.titleMedium, color = Nova.text)
            Text(wake, style = MaterialTheme.typography.bodySmall, color = Nova.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Hairline()
}

/** What the recognizer hears right now, shown as a live caption. */
@Composable
private fun LiveCaption(partial: String?) {
    AnimatedVisibility(partial != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiveBars(Nova.tide, active = true, modifier = Modifier.size(width = 20.dp, height = 16.dp))
            Text(
                "“${partial.orEmpty()}”",
                style = MaterialTheme.typography.bodyLarge,
                color = Nova.tide,
            )
        }
    }
}

@Composable
private fun Composer(text: String, onText: (String) -> Unit, onSend: () -> Unit, onTalk: () -> Unit, hearing: Boolean) {
    val typing = text.isNotBlank()
    val ring by animateColorAsState(if (hearing) Nova.tide.copy(alpha = 0.6f) else Nova.line, tween(200, easing = NovaEase), label = "composerRing")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Nova.surface)
            .border(1.dp, ring, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = text,
            onValueChange = onText,
            modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Nova.text),
            cursorBrush = SolidColor(Nova.accent),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) Text("Ask Nova", style = MaterialTheme.typography.bodyLarge, color = Nova.textFaint)
                    inner()
                }
            },
        )
        Spacer(Modifier.size(8.dp))
        AnimatedContent(
            typing,
            transitionSpec = {
                (scaleIn(tween(180, easing = NovaEase), initialScale = 0.9f) + fadeIn(tween(180))) togetherWith
                    (scaleOut(tween(120), targetScale = 0.9f) + fadeOut(tween(120)))
            },
            label = "composerAction",
        ) { isTyping ->
            FilledIconButton(
                onClick = { if (isTyping) onSend() else onTalk() },
                modifier = Modifier.size(44.dp),
                shape = RoundedCornerShape(12.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nova.accent, contentColor = Nova.onAccent),
            ) {
                Icon(if (isTyping) NovaIcons.Send else NovaIcons.Mic, if (isTyping) "Send" else "Talk", modifier = Modifier.size(20.dp))
            }
        }
    }
}

private val SUGGESTIONS = listOf(
    "Navigate to the office",
    "Read my notifications",
    "Set a timer for 10 minutes",
    "Play something relaxing",
    "Call Shruti",
)
