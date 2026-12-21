package com.nova.agent.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * Nova's kit: thin wrappers over Material 3 components, so behaviour, accessibility (roles,
 * focus, touch targets) and state handling come from the platform. The wrappers only pin Nova's
 * colours, shapes and sizes. Custom drawing is limited to the orb, the state dot and live bars.
 */

// ───────────────────────────── motion ─────────────────────────────
// One easing curve everywhere. Feedback 120–180ms, menus ~200ms, entrances 300–500ms.

val NovaEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/** Fades and rises content in once, staggered by [index] (capped so late items don't lag). */
fun Modifier.enter(index: Int = 0, distance: Dp = 8.dp): Modifier = composed {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index.coerceAtMost(6) * 50L)
        p.animateTo(1f, tween(420, easing = NovaEase))
    }
    graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * distance.toPx()
    }
}

// ───────────────────────────── surfaces ─────────────────────────────

/** A card: one surface step above the page and a hairline. Depth comes from steps, not glow. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = Nova.surface, contentColor = Nova.text),
        border = BorderStroke(1.dp, Nova.line),
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

/** Scrollable screen whose title names the page. */
@Composable
fun ScreenColumn(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(top = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.enter(0), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.displaySmall, color = Nova.text, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Nova.textDim) }
        }
        Spacer(Modifier.height(4.dp))
        content()
    }
}

/** A small section label, in sentence case. */
@Composable
fun Eyebrow(text: String, color: Color = Nova.textFaint) =
    Text(text, style = MaterialTheme.typography.labelMedium, color = color)

/** Section title inside a panel, with an optional icon in the muted text colour. */
@Composable
fun PanelTitle(title: String, icon: ImageVector? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        icon?.let { Icon(it, null, tint = Nova.textFaint, modifier = Modifier.size(18.dp)) }
        Text(title, style = MaterialTheme.typography.titleLarge, color = Nova.text, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** A neutral icon tile. Colour belongs to status, not to icons. */
@Composable
fun IconChip(icon: ImageVector, size: Dp = 36.dp) {
    Surface(
        Modifier.size(size),
        shape = MaterialTheme.shapes.small,
        color = Nova.raised,
        contentColor = Nova.textDim,
        border = BorderStroke(1.dp, Nova.line),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
fun Hint(text: String, color: Color = Nova.textDim) = Text(text, style = MaterialTheme.typography.bodySmall, color = color)

@Composable
fun Hairline() = HorizontalDivider(thickness = 1.dp, color = Nova.line)

// ───────────────────────────── controls ─────────────────────────────

/** Primary: the off-white accent, one per screen. Tonal: the raised surface. Ghost: hairline only. */
enum class Tone { Primary, Tonal, Ghost, Danger }

@Composable
fun NovaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val m = modifier.heightIn(min = 44.dp)
    val shape = MaterialTheme.shapes.small
    val padding = PaddingValues(horizontal = 16.dp)
    val content: @Composable RowScope.() -> Unit = {
        icon?.let {
            Icon(it, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when (tone) {
        Tone.Primary -> Button(
            onClick, m, enabled, shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Nova.accent, contentColor = Nova.onAccent,
                disabledContainerColor = Nova.raised, disabledContentColor = Nova.textFaint,
            ),
            contentPadding = padding, content = content,
        )
        Tone.Tonal -> FilledTonalButton(
            onClick, m, enabled, shape,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = Nova.raised, contentColor = Nova.text,
                disabledContainerColor = Nova.surface, disabledContentColor = Nova.textFaint,
            ),
            border = BorderStroke(1.dp, Nova.line),
            contentPadding = padding, content = content,
        )
        Tone.Ghost -> OutlinedButton(
            onClick, m, enabled, shape,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Nova.textDim, disabledContentColor = Nova.textFaint),
            border = BorderStroke(1.dp, Nova.line),
            contentPadding = padding, content = content,
        )
        Tone.Danger -> OutlinedButton(
            onClick, m, enabled, shape,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Nova.danger, disabledContentColor = Nova.textFaint),
            border = BorderStroke(1.dp, Nova.danger.copy(alpha = 0.3f)),
            contentPadding = padding, content = content,
        )
    }
}

/**
 * Nova's signature: a small dot in a state colour. [live] adds a slow ring, only for things
 * that really are live (listening, downloading).
 */
@Composable
fun StateDot(color: Color, modifier: Modifier = Modifier, live: Boolean = false) {
    val clock = if (live) rememberClock() else null
    Canvas(modifier.size(8.dp)) {
        clock?.let {
            val p = (it.value * 0.6f) % 1f
            drawCircle(color.copy(alpha = 0.4f * (1 - p)), radius = size.minDimension / 2 * (1 + 1.2f * p))
        }
        drawCircle(color, radius = size.minDimension / 2)
    }
}

/** A quiet status chip: state dot plus text in the secondary colour. */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier, live: Boolean = false) {
    Surface(
        modifier,
        shape = MaterialTheme.shapes.extraSmall,
        color = Nova.raised,
        contentColor = Nova.textDim,
        border = BorderStroke(1.dp, Nova.line),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StateDot(color, live = live)
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Material segmented buttons: the selected segment is one surface step up, no checkmark. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, o ->
            SegmentedButton(
                selected = o == selected,
                onClick = { onSelect(o) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.small),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = Nova.lit, activeContentColor = Nova.text, activeBorderColor = Nova.line,
                    inactiveContainerColor = Nova.surface, inactiveContentColor = Nova.textFaint, inactiveBorderColor = Nova.line,
                ),
                icon = {},
                label = {
                    Text(label(o), style = MaterialTheme.typography.labelMedium, maxLines = 2,
                        textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                },
            )
        }
    }
}

/** Material switch in Nova's colours. The off thumb stays visible against the dark track. */
@Composable
fun NovaSwitch(checked: Boolean, onChange: ((Boolean) -> Unit)?) {
    Switch(
        checked, onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Nova.onAccent, checkedTrackColor = Nova.accent, checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = Nova.textFaint, uncheckedTrackColor = Nova.raised, uncheckedBorderColor = Nova.textFaint.copy(alpha = 0.5f),
        ),
    )
}

/** A whole row that toggles a switch, announced as one switch to TalkBack. */
@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraSmall)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
            subtitle?.let { Hint(it) }
        }
        NovaSwitch(checked, null)
    }
}

@Composable
fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    onChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = Nova.text, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = Nova.textDim)
        }
        Slider(
            value, onChange, valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Nova.accent, activeTrackColor = Nova.accent, inactiveTrackColor = Nova.lit,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

/** Material outlined text field in Nova's colours. The label sits above, not floating in the border. */
@Composable
fun NovaField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    imeAction: ImeAction = ImeAction.Done,
    onAction: () -> Unit = {},
    visual: VisualTransformation = VisualTransformation.None,
    fieldModifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        label?.let { Eyebrow(it) }
        OutlinedTextField(
            value, onValueChange,
            modifier = fieldModifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium,
            placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium) },
            visualTransformation = visual,
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            keyboardActions = KeyboardActions(onAny = { onAction() }),
            singleLine = singleLine,
            minLines = minLines,
            shape = MaterialTheme.shapes.small,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Nova.text, unfocusedTextColor = Nova.text,
                focusedContainerColor = Nova.raised, unfocusedContainerColor = Nova.raised,
                focusedBorderColor = Nova.accent.copy(alpha = 0.24f), unfocusedBorderColor = Nova.line,
                cursorColor = Nova.accent,
                focusedPlaceholderColor = Nova.textFaint, unfocusedPlaceholderColor = Nova.textFaint,
            ),
        )
    }
}

/** A requirement row: a Lucide circle that crossfades to a green check circle when [ok]. */
@Composable
fun CheckRow(label: String, ok: Boolean, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Crossfade(ok, animationSpec = tween(240, easing = NovaEase), label = "check") { done ->
            Icon(
                if (done) NovaIcons.CircleCheck else NovaIcons.Circle, null,
                tint = if (done) Nova.ok else Nova.textFaint, modifier = Modifier.size(20.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (ok) Nova.text else Nova.textDim)
            detail?.let { Hint(it, Nova.textFaint) }
        }
    }
}

/** Material determinate progress ring, eased between values. */
@Composable
fun ProgressRing(progress: Float, color: Color, modifier: Modifier = Modifier, stroke: Dp = 4.dp) {
    val p by animateFloatAsState(progress, tween(600, easing = NovaEase), label = "ring")
    CircularProgressIndicator(
        progress = { p },
        modifier = modifier,
        color = color,
        strokeWidth = stroke,
        trackColor = Nova.lit,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
    )
}
