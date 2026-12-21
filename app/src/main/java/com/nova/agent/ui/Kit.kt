package com.nova.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * Nova's kit: thin wrappers over Material 3 and Foundation, so behaviour, accessibility (roles,
 * focus, touch targets) and state handling come from the platform. The wrappers pin Nova's
 * colours, shapes, sizes and motion. The rules they encode are in DESIGN.md.
 */

// ───────────────────────────── motion ─────────────────────────────

/** Kept for existing call sites; new code uses [Motion.EaseOut] or [Motion.EaseInOut]. */
val NovaEase = Motion.EaseOut

/**
 * Fades and rises content in once, [Motion.STAGGER] ms after the previous [index]. Rows past
 * [Motion.STAGGER_CAP] arrive together so long lists don't crawl. With reduced motion it simply
 * appears.
 */
fun Modifier.enter(index: Int = 0, distance: Dp = 8.dp): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val p = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (reduced) return@LaunchedEffect p.snapTo(1f)
        delay(index.coerceIn(0, Motion.STAGGER_CAP) * Motion.STAGGER.toLong())
        p.animateTo(1f, tween(Motion.ENTER, easing = Motion.EaseOut))
    }
    graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * distance.toPx()
    }
}

/** Scales to [Motion.PressScale] while [interactionSource] is pressed. Any pressable surface uses it. */
fun Modifier.pressScale(interactionSource: InteractionSource): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (pressed) Motion.PressScale else 1f,
        tween(Motion.PRESS, easing = Motion.EaseOut),
        label = "press",
    )
    graphicsLayer { scaleX = s; scaleY = s }
}

/**
 * A visible ring while [interactionSource] has keyboard / D-pad focus. Drawn inside the bounds,
 * so a clipping parent can't cut it off. Touch never focuses buttons, so it only shows when needed.
 */
fun Modifier.focusRing(interactionSource: InteractionSource, shape: Shape): Modifier = composed {
    val focused by interactionSource.collectIsFocusedAsState()
    if (focused) border(Measure.FocusRing, Nova.focus, shape) else this
}

/** One short pulse each time [trigger] changes (not on first composition): the thing that succeeded. */
fun Modifier.successPulse(trigger: Any?): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val s = remember { Animatable(1f) }
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(trigger) {
        if (!seen) { seen = true; return@LaunchedEffect }
        if (reduced) return@LaunchedEffect
        s.animateTo(Motion.PulseScale, tween(Motion.PRESS, easing = Motion.EaseOut))
        s.animateTo(1f, tween(Motion.QUICK, easing = Motion.EaseInOut))
    }
    graphicsLayer { scaleX = s.value; scaleY = s.value }
}

/**
 * Swaps one icon (or any small glyph) for another: the new one scales up from 0.8 and fades in
 * while the old one shrinks, blurs and fades out underneath.
 */
@Composable
fun <T> IconSwap(target: T, modifier: Modifier = Modifier, label: String = "iconSwap", content: @Composable (T) -> Unit) {
    AnimatedContent(
        target,
        modifier,
        transitionSpec = {
            val enter = tween<Float>(Motion.QUICK, easing = Motion.EaseOut)
            val exit = tween<Float>(Motion.exit(Motion.QUICK), easing = Motion.EaseOut)
            (fadeIn(enter) + scaleIn(enter, initialScale = Motion.SwapScale)) togetherWith
                (fadeOut(exit) + scaleOut(exit, targetScale = Motion.SwapScale)) using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.Center,
        label = label,
    ) { t ->
        val blur by transition.animateDp({ tween(Motion.QUICK, easing = Motion.EaseOut) }, label = "swapBlur") {
            if (it == EnterExitState.Visible) 0.dp else Motion.SwapBlur
        }
        Box(Modifier.blur(blur, BlurredEdgeTreatment.Unbounded)) { content(t) }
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

/**
 * Scrollable screen whose title names the page. [trailing] is the page action: it always sits at
 * the top right, so people find it by position.
 */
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
            .padding(horizontal = Measure.Gutter)
            .padding(top = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.enter(0), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.displaySmall, color = Nova.text, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Nova.textDim, modifier = Modifier.widthIn(max = Measure.Prose))
            }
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

/** Secondary running text. Capped at [Measure.Prose] so lines stay readable on wide screens. */
@Composable
fun Hint(text: String, color: Color = Nova.textDim) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.widthIn(max = Measure.Prose))

@Composable
fun Hairline() = HorizontalDivider(thickness = 1.dp, color = Nova.line)

/**
 * An empty list or log: says what will appear here and, when the user can fill it, offers the
 * action that does.
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(32.dp).enter(0),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconChip(icon, 48.dp)
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = Nova.text, textAlign = TextAlign.Center)
        Text(
            body, style = MaterialTheme.typography.bodySmall, color = Nova.textDim, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = Measure.Prose),
        )
        action?.let { Spacer(Modifier.height(8.dp)); it() }
    }
}

// ───────────────────────────── controls ─────────────────────────────

/** Primary: the off-white accent, one per screen. Tonal: the raised surface. Ghost: hairline only. */
enum class Tone { Primary, Tonal, Ghost, Danger }

/**
 * Nova's button. Labels wrap instead of clipping; the button grows taller, never wider than its
 * container. It scales to 0.97 on press and shows a focus ring for the keyboard.
 *
 * [busy]: the button becomes its own progress state (a spinner and [busyLabel] in place, at full
 * strength) and ignores further taps. [disabledReason]: shown under a disabled button, so it is
 * never disabled without saying why.
 */
@Composable
fun NovaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    busyLabel: String? = null,
    disabledReason: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.small
    val button = Modifier
        .heightIn(min = Measure.Touch)
        .pressScale(source)
        .focusRing(source, shape)
        .semantics { if (busy && busyLabel == null) stateDescription = "Working" }
    val padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
    val click = { if (!busy) onClick() }
    val content: @Composable RowScope.() -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            // The idle label keeps its place in layout while busy, so the button doesn't resize.
            Row(
                // Hidden while busy: invisible and silent to TalkBack, which reads the busy label instead.
                Modifier.graphicsLayer { alpha = if (busy) 0f else 1f }.then(if (busy) Modifier.clearAndSetSemantics { } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon?.let {
                    Icon(it, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(text, textAlign = TextAlign.Center)
            }
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                busyLabel?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(it, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    val body: @Composable (Modifier) -> Unit = { m ->
        when (tone) {
            Tone.Primary -> Button(
                click, m, enabled, shape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Nova.accent, contentColor = Nova.onAccent,
                    disabledContainerColor = Nova.raised, disabledContentColor = Nova.textFaint,
                ),
                contentPadding = padding, interactionSource = source, content = content,
            )
            Tone.Tonal -> FilledTonalButton(
                click, m, enabled, shape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Nova.raised, contentColor = Nova.text,
                    disabledContainerColor = Nova.surface, disabledContentColor = Nova.textFaint,
                ),
                border = BorderStroke(1.dp, Nova.line),
                contentPadding = padding, interactionSource = source, content = content,
            )
            Tone.Ghost -> OutlinedButton(
                click, m, enabled, shape,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Nova.textDim, disabledContentColor = Nova.textFaint),
                border = BorderStroke(1.dp, Nova.line),
                contentPadding = padding, interactionSource = source, content = content,
            )
            Tone.Danger -> OutlinedButton(
                click, m, enabled, shape,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Nova.danger, disabledContentColor = Nova.textFaint),
                border = BorderStroke(1.dp, if (enabled) Nova.dangerLine else Nova.line),
                contentPadding = padding, interactionSource = source, content = content,
            )
        }
    }
    val reason = disabledReason?.takeIf { !enabled }
    if (reason != null) WithReason(reason, modifier) { body(button) } else body(modifier.then(button))
}

/**
 * Lays [reason] under [control]: the control gets the caller's constraints exactly as it would
 * alone (so fillMaxWidth still fills and wrap-content still wraps), and the reason wraps to the
 * control's width. Showing or hiding the reason never resizes the control.
 */
@Composable
private fun WithReason(reason: String, modifier: Modifier, control: @Composable () -> Unit) {
    Layout(
        content = {
            control()
            Text(reason, style = MaterialTheme.typography.bodySmall, color = Nova.textFaint)
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val c = measurables[0].measure(constraints)
        val r = measurables[1].measure(Constraints(maxWidth = c.width))
        val gap = 6.dp.roundToPx()
        layout(c.width, c.height + gap + r.height) {
            c.place(0, 0)
            r.place(0, c.height + gap)
        }
    }
}

/** A square icon-only button on the accent, for send and talk. Same press and focus as [NovaButton]. */
@Composable
fun NovaIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.medium
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.size(Measure.Touch).pressScale(source).focusRing(source, shape),
        shape = shape,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Nova.accent, contentColor = Nova.onAccent),
        interactionSource = source,
    ) { Icon(icon, contentDescription, modifier = Modifier.size(20.dp)) }
}

/**
 * Press and hold for [Motion.HOLD] ms to confirm a destructive action that can't be undone. A
 * fill sweeps across while held; letting go, sliding off or scrolling cancels and the fill snaps
 * back. Keyboard, Switch Access and TalkBack can't hold, so for them activation opens a confirm
 * dialog instead.
 */
@Composable
fun HoldButton(
    text: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = NovaIcons.Trash,
    confirmTitle: String = text,
    confirmBody: String = "This can't be undone.",
    enabled: Boolean = true,
    disabledReason: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val confirm by rememberUpdatedState(onConfirm)
    val fill = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.small
    val scale by animateFloatAsState(if (held) Motion.PressScale else 1f, tween(Motion.PRESS, easing = Motion.EaseOut), label = "holdPress")
    val tint = if (enabled) Nova.danger else Nova.textFaint

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Measure.Touch)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .border(1.dp, if (enabled) Nova.dangerLine else Nova.line, shape)
                .drawBehind { drawRect(Nova.dangerFill, size = Size(size.width * fill.value, size.height)) }
                .focusRing(source, shape)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    if (enabled) onClick(label = text) { asking = true; true } else disabled()
                }
                .focusable(enabled, source)
                .onKeyEvent {
                    val activate = it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.Spacebar || it.key == Key.DirectionCenter
                    if (enabled && activate && it.type == KeyEventType.KeyUp) { asking = true; true } else false
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(onPress = {
                        held = true
                        // Timed on real frames, not a tween: tweens collapse to nothing when the user
                        // turns animations off, and the hold must still take a full second.
                        val run = scope.launch {
                            val from = fill.value
                            val start = withFrameNanos { it }
                            while (true) {
                                val f = from + (withFrameNanos { it } - start) / 1_000_000f / Motion.HOLD
                                if (f >= 1f) break
                                fill.snapTo(f)
                            }
                            fill.snapTo(1f)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            confirm()
                        }
                        tryAwaitRelease()
                        held = false
                        if (run.isActive) {
                            run.cancel()
                            scope.launch { fill.animateTo(0f, tween(Motion.exit(Motion.MENU), easing = Motion.EaseOut)) }
                        } else {
                            fill.snapTo(0f)
                        }
                    })
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            icon?.let {
                Icon(it, null, tint = tint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, color = tint, textAlign = TextAlign.Center)
        }
        disabledReason?.takeIf { !enabled }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Nova.textFaint)
        }
    }

    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(confirmTitle) },
        text = { Text(confirmBody) },
        confirmButton = { NovaButton(confirmTitle, { asking = false; confirm() }, tone = Tone.Danger) },
        dismissButton = { NovaButton("Cancel", { asking = false }, tone = Tone.Ghost) },
        containerColor = Nova.raised,
        titleContentColor = Nova.text,
        textContentColor = Nova.textDim,
    )
}

/**
 * Nova's dot: a small dot in a state colour. [live] adds a slow ring, only for things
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

/** A quiet status chip: state dot plus text in the secondary colour. The words carry the meaning. */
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
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Gap between a segmented control's frame and its sliding pill. */
private val SegmentInset = 3.dp

/**
 * Segmented choice. The selected pill glides to the new choice (ease-in-out) instead of jumping,
 * and reads at a glance in grayscale too: a lit fill, a brighter edge and full-strength text.
 */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val index = options.indexOf(selected).coerceAtLeast(0)
    val n = options.size.coerceAtLeast(1)
    val outer = MaterialTheme.shapes.small
    val inner = RoundedCornerShape(Radius.control - SegmentInset)
    // The pill glides between slot positions; measured with onSizeChanged (not BoxWithConstraints)
    // so parents may still ask this control for its intrinsic size.
    val pos by animateFloatAsState(index.toFloat(), tween(Motion.MENU, easing = Motion.EaseInOut), label = "segmentPill")
    var rowWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Box(Modifier.fillMaxWidth().clip(outer).background(Nova.surface).border(1.dp, Nova.line, outer).padding(SegmentInset)) {
        Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min).onSizeChanged { rowWidth = it.width }) {
            if (rowWidth > 0) Box(
                Modifier.offset { IntOffset((rowWidth / n * pos).roundToInt(), 0) }
                    .width(with(density) { (rowWidth / n).toDp() }).fillMaxHeight()
                    .clip(inner).background(Nova.lit).border(1.dp, Nova.text.copy(alpha = 0.14f), inner),
            )
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                options.forEachIndexed { i, o ->
                    val source = remember { MutableInteractionSource() }
                    val on = i == index
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = Measure.Touch - SegmentInset * 2)
                            .clip(inner)
                            .focusRing(source, inner)
                            .selectable(on, source, ripple(), role = Role.RadioButton) { onSelect(o) }
                            .pressScale(source)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label(o),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (on) FontWeight(500) else FontWeight(400),
                            color = if (on) Nova.text else Nova.textDim,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Nova's switch. The knob glides along the track and stretches ~12% while it travels, then
 * settles back to round. [onChange] null = display only (the whole [ToggleRow] is the target).
 */
@Composable
fun NovaSwitch(checked: Boolean, onChange: ((Boolean) -> Unit)?) {
    val source = remember { MutableInteractionSource() }
    val p by animateFloatAsState(if (checked) 1f else 0f, tween(Motion.MENU, easing = Motion.EaseInOut), label = "knob")
    val m = if (onChange != null) {
        Modifier
            .minimumInteractiveComponentSize()
            .toggleable(checked, source, null, role = Role.Switch, onValueChange = onChange)
    } else Modifier
    Box(m, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 52.dp, height = 32.dp).focusRing(source, CircleShape)) {
            val h = size.height
            drawRoundRect(lerp(Nova.raised, Nova.accent, p), cornerRadius = CornerRadius(h / 2))
            if (p < 1f) drawRoundRect(
                Nova.textFaint.copy(alpha = 0.5f * (1f - p)),
                topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                size = Size(size.width - 1.dp.toPx(), h - 1.dp.toPx()),
                cornerRadius = CornerRadius(h / 2), style = Stroke(1.dp.toPx()),
            )
            val d = 20.dp.toPx()
            val pad = (h - d) / 2
            // 4p(1-p) peaks at 1 halfway: the knob is longest mid-travel and round at rest.
            val w = d * (1f + Motion.Squash * 4f * p * (1f - p))
            val cx = pad + d / 2 + (size.width - pad * 2 - d) * p
            drawRoundRect(
                lerp(Nova.textFaint, Nova.onAccent, p),
                topLeft = Offset(cx - w / 2, pad),
                size = Size(w, d),
                cornerRadius = CornerRadius(d / 2),
            )
        }
    }
}

/** A whole row that toggles a switch, announced as one switch to TalkBack. */
@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null) {
    val source = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.extraSmall
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Measure.Touch)
            .clip(shape)
            .focusRing(source, shape)
            .toggleable(checked, source, ripple(), role = Role.Switch, onValueChange = onChange)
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

/**
 * Material outlined text field in Nova's colours. The label always sits above the field; the
 * placeholder only shows an example. [error] marks the field invalid and sits right under it:
 * say how to fix it ("Enter a number from 1 to 60"), not just what's wrong.
 */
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
    error: String? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        label?.let { Eyebrow(it, if (error != null) Nova.danger else Nova.textFaint) }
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
            isError = error != null,
            supportingText = error?.let { { Text(it, style = MaterialTheme.typography.bodySmall) } },
            shape = MaterialTheme.shapes.small,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Nova.text, unfocusedTextColor = Nova.text, errorTextColor = Nova.text,
                focusedContainerColor = Nova.raised, unfocusedContainerColor = Nova.raised, errorContainerColor = Nova.raised,
                // Focus is a clear off-white ring, not a faint tint.
                focusedBorderColor = Nova.focus, unfocusedBorderColor = Nova.line, errorBorderColor = Nova.danger,
                cursorColor = Nova.accent, errorCursorColor = Nova.danger,
                focusedPlaceholderColor = Nova.textFaint, unfocusedPlaceholderColor = Nova.textFaint, errorPlaceholderColor = Nova.textFaint,
                errorSupportingTextColor = Nova.danger,
            ),
        )
    }
}

/** A requirement row: a Lucide circle that swaps to a green check circle, and pulses once, when [ok]. */
@Composable
fun CheckRow(label: String, ok: Boolean, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        IconSwap(ok, Modifier.successPulse(ok), label = "check") { done ->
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
    val p by animateFloatAsState(progress, tween(Motion.ENTER, easing = Motion.EaseInOut), label = "ring")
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
