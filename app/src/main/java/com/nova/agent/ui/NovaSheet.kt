package com.nova.agent.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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

    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(380, easing = NovaEase)) }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.6f))))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close Nova", onClick = onDismiss)
            .imePadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val shape = RoundedCornerShape(20.dp)
        Box(
            Modifier
                .padding(8.dp)
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - appear.value) * 48.dp.toPx() }
                .clip(shape)
                .background(Nova.night)
                .border(1.dp, Nova.line, shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            AmbientBackground(state, Modifier.matchParentSize())
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(width = 40.dp, height = 4.dp).clip(CircleShape).background(Nova.lit))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VoiceOrb(state, 64.dp)
                    Column(Modifier.weight(1f)) {
                        Eyebrow("Nova · ${channel.label}")
                        Text(state.label, style = MaterialTheme.typography.titleLarge, color = Nova.text)
                    }
                }
                if (partial.isNotBlank() && state.isBusy) {
                    Text("“$partial”", style = MaterialTheme.typography.bodyLarge, color = Nova.tide)
                }
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    recent.forEach { MessageRow(it) }
                }
                PromptBar(prompt) { graph.pipeline.prompts.answer(it) }
                sharedText?.let {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Nova.surface)
                            .border(1.dp, Nova.line, RoundedCornerShape(12.dp)).padding(12.dp),
                    ) {
                        Eyebrow("Shared")
                        Text(it.take(160), style = MaterialTheme.typography.bodySmall, color = Nova.textDim)
                    }
                }
                if (showInput) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NovaField(
                            text, { text = it },
                            placeholder = if (sharedText != null) "What should Nova do with this?" else "Ask Nova",
                            modifier = Modifier.weight(1f),
                            fieldModifier = Modifier.focusRequester(focus),
                            imeAction = ImeAction.Send,
                            onAction = ::send,
                        )
                        FilledIconButton(
                            onClick = ::send,
                            modifier = Modifier.size(44.dp),
                            shape = MaterialTheme.shapes.small,
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nova.accent, contentColor = Nova.onAccent),
                        ) { Icon(NovaIcons.Send, "Send", modifier = Modifier.size(20.dp)) }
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
