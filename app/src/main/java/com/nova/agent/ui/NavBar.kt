package com.nova.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.nova.agent.pipeline.PipelineState

private val LABELS = listOf("Talk", "Voice", "Settings", "Trace", "Setup")

@Composable
private fun iconFor(i: Int): ImageVector = when (i) {
    0 -> NovaIcons.Chat
    1 -> NovaIcons.Voice
    2 -> NovaIcons.Tune
    3 -> NovaIcons.Trace
    else -> NovaIcons.Setup
}

/**
 * Bottom dock: Material's navigation bar inside Nova's rounded card. The selected tab gets
 * a surface-step indicator. Talk carries Nova's state dot (a Material badge) so you can see Nova
 * is awake from any tab.
 */
@Composable
fun NovaNavBar(selected: Int, state: PipelineState, onSelect: (Int) -> Unit) {
    val dot by animateColorAsState(state.accent(), tween(300, easing = NovaEase), label = "navDot")
    Surface(
        Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = Nova.surface,
        border = BorderStroke(1.dp, Nova.line),
    ) {
        NavigationBar(Modifier.height(72.dp), containerColor = Color.Transparent, tonalElevation = 0.dp, windowInsets = WindowInsets(0)) {
            LABELS.forEachIndexed { i, label ->
                NavigationBarItem(
                    selected = i == selected,
                    onClick = { onSelect(i) },
                    icon = {
                        BadgedBox(badge = {
                            if (i == 0 && state != PipelineState.STOPPED) Badge(containerColor = dot)
                        }) { Icon(iconFor(i), null, modifier = Modifier.size(20.dp)) }
                    },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize)) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Nova.text, selectedTextColor = Nova.text, indicatorColor = Nova.lit,
                        unselectedIconColor = Nova.textFaint, unselectedTextColor = Nova.textFaint,
                    ),
                )
            }
        }
    }
}
