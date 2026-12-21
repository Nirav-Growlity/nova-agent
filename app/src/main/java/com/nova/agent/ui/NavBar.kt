package com.nova.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nova.agent.pipeline.PipelineState
import kotlin.math.roundToInt

private val LABELS = listOf("Talk", "Voice", "Settings", "Trace", "Setup")

@Composable
private fun iconFor(i: Int): ImageVector = when (i) {
    0 -> NovaIcons.Chat
    1 -> NovaIcons.Voice
    2 -> NovaIcons.Tune
    3 -> NovaIcons.Trace
    else -> NovaIcons.Setup
}

/** The selected-tab pill behind the icon. */
private val PillWidth = 56.dp
private val PillHeight = 32.dp

/**
 * Bottom dock, pinned to the screen's bottom edge where the thumb already is. One pill sits behind
 * the selected tab's icon and glides (ease-in-out) to the next tab instead of jumping; the
 * selected tab also gets full-strength text and a heavier label, so it reads in grayscale. Talk
 * carries Nova's state dot so you can see Nova is awake from any tab.
 */
@Composable
fun NovaNavBar(selected: Int, state: PipelineState, onSelect: (Int) -> Unit) {
    val dot by animateColorAsState(state.accent(), tween(Motion.AMBIENT, easing = Motion.EaseInOut), label = "navDot")
    Surface(
        Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = Nova.surface,
        border = BorderStroke(1.dp, Nova.line),
    ) {
        val pos by animateFloatAsState(selected.toFloat(), tween(Motion.MENU, easing = Motion.EaseInOut), label = "navPill")
        var width by remember { mutableIntStateOf(0) }
        Box(Modifier.padding(vertical = 8.dp).onSizeChanged { width = it.width }) {
            if (width > 0) Box(
                Modifier.offset {
                    val slot = width / LABELS.size.toFloat()
                    IntOffset((slot * pos + (slot - PillWidth.toPx()) / 2).roundToInt(), 0)
                }.size(PillWidth, PillHeight).clip(CircleShape).background(Nova.lit),
            )
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                LABELS.forEachIndexed { i, label ->
                    val on = i == selected
                    val source = remember { MutableInteractionSource() }
                    val tint = if (on) Nova.text else Nova.textFaint
                    Column(
                        Modifier
                            .weight(1f)
                            .height(56.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .focusRing(source, MaterialTheme.shapes.medium)
                            .selectable(on, source, ripple(bounded = false, radius = 32.dp), role = Role.Tab) { onSelect(i) }
                            .pressScale(source),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Top),
                    ) {
                        Box(Modifier.width(PillWidth).height(PillHeight), contentAlignment = Alignment.Center) {
                            Icon(iconFor(i), null, tint = tint, modifier = Modifier.size(20.dp))
                            if (i == 0 && state != PipelineState.STOPPED) {
                                StateDot(dot, Modifier.align(Alignment.TopEnd).offset(x = (-14).dp, y = 6.dp))
                            }
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = Display),
                            fontWeight = if (on) FontWeight(500) else FontWeight(400),
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
