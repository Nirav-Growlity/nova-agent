package com.nova.agent.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.nova.agent.R
import com.nova.agent.pipeline.PipelineState

/**
 * Nova's palette, "Moonlight mono": near-black graphite and almost no colour, so the orb is the
 * only lit thing on screen. The graphite ramp (ink → text) is one OKLCH hue, 268° (cool grey),
 * moving only in lightness and a hair of chroma; at this chroma the 8-bit hex values are as close
 * to that hue as sRGB allows. New greys go on the same hue: oklch(L 0.003–0.012 268).
 * Contrast: every text colour reaches 4.5:1 on every surface step up to [lit].
 *
 * Colour only ever means something:
 *  - accent (off-white): primary actions, switches, the selected tab. Dark text on it
 *  - tide (pale cyan): Nova is hearing you
 *  - ember (moonlit gold): Nova is thinking, acting or speaking
 *  - slate: Nova is asleep (wake word off)
 *  - ok / danger: done and failed, toned down to sit in the ramp
 */
@Immutable
object Nova {
    val ink = Color(0xFF08090A)
    val night = Color(0xFF0E0F11)
    val surface = Color(0xFF16171A)
    val raised = Color(0xFF1E1F23)
    /** One step above [raised], for the selected segment or tab. */
    val lit = Color(0xFF27292D)
    /** Hairline: primary text at ~8%. Translucent, so it works on every surface step. */
    val line = Color(0x16ECEDEF)

    val text = Color(0xFFECEDEF)
    val textDim = Color(0xFFA3A5AB)
    /** oklch(0.65 0.012 268): the dimmest text that still reads at 4.5:1 on [lit]. */
    val textFaint = Color(0xFF8C8F97)

    /** The chrome accent. Off-white, so the state colours below are the only colour in the UI. */
    val accent = text
    val onAccent = ink

    val slate = Color(0xFF5F646C)
    val tide = Color(0xFF9FD8E6)
    val ember = Color(0xFFE6C48F)
    val ok = Color(0xFF4CC38A)
    /** oklch(0.66 0.19 23): lifted so error text reaches 4.5:1 on [raised] fields. */
    val danger = Color(0xFFF05658)

    /** The keyboard focus ring. Off-white so it reads on every surface and on the accent itself. */
    val focus = text.copy(alpha = 0.72f)
    /** Outline of a destructive control: the danger hue, faded, never a different red. */
    val dangerLine = danger.copy(alpha = 0.32f)
    /** Fill that sweeps across a hold-to-confirm button. */
    val dangerFill = danger.copy(alpha = 0.22f)
    /** Scrim under sheets and dialogs: the page's own graphite, not pure black. */
    val scrim = ink
}

/**
 * Motion tokens. Every duration and curve in the UI comes from here.
 *  - Entrances and exits ease out ([EaseOut]); movement from place to place eases in and out
 *    ([EaseInOut]); nothing overshoots.
 *  - Exits run ~20% shorter than their entrance ([exit]).
 *  - Only transform and opacity animate on large layers.
 */
@Immutable
object Motion {
    /** Strong ease-out, cubic-bezier(0.23, 1, 0.32, 1): entrances, exits, feedback. */
    val EaseOut = androidx.compose.animation.core.CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    /** Strong ease-in-out, cubic-bezier(0.77, 0, 0.175, 1): a pill gliding, a panel sliding. */
    val EaseInOut = androidx.compose.animation.core.CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

    /** Press feedback (scale to [PressScale] and back). */
    const val PRESS = 140
    /** Small swaps: icons, pills, a check crossfading in. */
    const val QUICK = 180
    /** Menus, popovers, segmented pill glide, the switch knob. */
    const val MENU = 220
    /** Cards and panels entering, the bottom sheet, tab content. */
    const val ENTER = 320
    /** Slow ambient changes: the backdrop wash and orb colour following Nova's state. */
    const val AMBIENT = 600
    /** Press-and-hold to confirm a destructive action. */
    const val HOLD = 1000

    /** An exit is ~20% shorter than the entrance it reverses. */
    fun exit(enter: Int) = (enter * 0.8f).toInt()

    /** Delay between list rows entering, and how many rows stagger before the rest arrive together. */
    const val STAGGER = 30
    const val STAGGER_CAP = 10
    /** Details settling inside a card: title, then figures, then secondary text. */
    const val DETAIL_BEAT = 45

    const val PressScale = 0.97f
    /** Popovers and dialogs grow from here to 1. */
    const val PopScale = 0.95f
    /** One success pulse. */
    const val PulseScale = 1.04f
    /** The outgoing icon in a swap. */
    const val SwapScale = 0.8f
    val SwapBlur = 4.dp
    /** The switch knob stretches this much along its travel while moving. */
    const val Squash = 0.12f
}

/**
 * Nine stops along an ease-out curve. Two-stop ramps band visibly on dark graphite; this
 * doesn't. Goes from [from] alpha at 0 to [to] alpha at 1, scaled by [color]'s own alpha.
 * Spread it into a Brush: `Brush.verticalGradient(*easedStops(Nova.night))`.
 */
fun easedStops(color: Color, from: Float = 1f, to: Float = 0f): Array<Pair<Float, Color>> {
    val curve = floatArrayOf(1f, 0.74f, 0.54f, 0.38f, 0.25f, 0.15f, 0.08f, 0.03f, 0f)
    return Array(curve.size) { i ->
        (i / (curve.size - 1f)) to color.copy(alpha = color.alpha * (to + (from - to) * curve[i]))
    }
}

/** Corner radii by size. Shapes below and any nested shape derive from these. */
@Immutable
object Radius {
    val chip = 8.dp
    val control = 10.dp
    val tile = 12.dp
    val card = 16.dp
    val sheet = 20.dp
    /** The corner of a chat bubble that points at its speaker. */
    val tail = 4.dp
}

/** Layout measures. */
@Immutable
object Measure {
    /** Running text stops here (~65 characters of body type), however wide the screen. */
    val Prose = 520.dp
    /** Smallest touch target. */
    val Touch = 44.dp
    /** Screen gutter: the one left and right edge every screen shares. */
    val Gutter = 20.dp
    /** Keyboard focus ring width, drawn inside the element so clipping parents can't cut it. */
    val FocusRing = 2.dp
}

/** The accent a pipeline state "glows" with. */
fun PipelineState.accent(): Color = when (this) {
    PipelineState.STOPPED -> Nova.slate
    PipelineState.IDLE_LISTENING, PipelineState.VERIFYING, PipelineState.TRANSCRIBING,
    PipelineState.FOLLOW_UP, PipelineState.ENROLLING -> Nova.tide
    PipelineState.THINKING, PipelineState.ACTING, PipelineState.SPEAKING -> Nova.ember
}

/** 0 = asleep, 1 = fully alive. Drives how much the orb and background move. */
fun PipelineState.energy(): Float = when (this) {
    PipelineState.STOPPED -> 0.15f
    PipelineState.IDLE_LISTENING -> 0.35f
    PipelineState.VERIFYING, PipelineState.FOLLOW_UP, PipelineState.ENROLLING -> 0.7f
    PipelineState.TRANSCRIBING, PipelineState.THINKING, PipelineState.ACTING, PipelineState.SPEAKING -> 1f
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun bricolage(weight: Int) = Font(
    R.font.bricolage,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun mono(weight: Int) = Font(
    R.font.jetbrains_mono,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Display = FontFamily(bricolage(400), bricolage(500), bricolage(600))
val Mono = FontFamily(mono(400), mono(500))

/** Weights 400 and 500 only; hierarchy comes from size and colour. No negative tracking under 40sp. */
private val typography = Typography(
    displaySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 32.sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 26.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight(400), fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight(400), fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight(400), fontSize = 13.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight(500), fontSize = 13.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Mono, fontWeight = FontWeight(400), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.01.em),
)

private val scheme = darkColorScheme(
    primary = Nova.accent,
    onPrimary = Nova.onAccent,
    primaryContainer = Nova.raised,
    onPrimaryContainer = Nova.text,
    secondary = Nova.textDim,
    onSecondary = Nova.ink,
    secondaryContainer = Nova.raised,
    onSecondaryContainer = Nova.text,
    tertiary = Nova.textDim,
    onTertiary = Nova.ink,
    tertiaryContainer = Nova.raised,
    onTertiaryContainer = Nova.text,
    background = Nova.night,
    onBackground = Nova.text,
    surface = Nova.surface,
    onSurface = Nova.text,
    surfaceVariant = Nova.raised,
    onSurfaceVariant = Nova.textDim,
    surfaceContainerLowest = Nova.ink,
    surfaceContainerLow = Nova.night,
    surfaceContainer = Nova.surface,
    surfaceContainerHigh = Nova.raised,
    surfaceContainerHighest = Nova.lit,
    outline = Nova.line,
    outlineVariant = Nova.line,
    error = Nova.danger,
    onError = Nova.ink,
    errorContainer = Nova.raised,
    onErrorContainer = Nova.danger,
    inverseSurface = Nova.text,
    inverseOnSurface = Nova.ink,
    scrim = Nova.scrim,
)

/** Radius by size: chips 8, controls 10, small cards 12, cards 16, sheets 20. */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(Radius.chip),
    small = RoundedCornerShape(Radius.control),
    medium = RoundedCornerShape(Radius.tile),
    large = RoundedCornerShape(Radius.card),
    extraLarge = RoundedCornerShape(Radius.sheet),
)

/** A faint, neutral ripple: feedback without the stock Android look. */
@OptIn(ExperimentalMaterial3Api::class)
private val ripple = RippleConfiguration(
    color = Nova.text,
    rippleAlpha = RippleAlpha(draggedAlpha = 0.08f, focusedAlpha = 0.10f, hoveredAlpha = 0.06f, pressedAlpha = 0.08f),
)

/**
 * Nova is always dark: it lives in cars, pockets and earbuds at night. Material 3 1.4 animates its
 * components with the standard (non-expressive) motion scheme, so they don't overshoot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovaTheme(content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // "Remove animations" (Accessibility) and animator scale 0 (Developer options) both set this.
    // Re-read on every resume: the user changes it in Settings, then comes back.
    fun read() = android.provider.Settings.Global.getFloat(
        context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
    ) == 0f
    var reduced by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(read()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        reduced = read()
        onPauseOrDispose { }
    }
    MaterialTheme(colorScheme = scheme, shapes = shapes, typography = typography) {
        CompositionLocalProvider(
            LocalRippleConfiguration provides ripple,
            LocalReducedMotion provides reduced,
            content = content,
        )
    }
}

/**
 * True when the user asked for less motion. Animations then jump to their end state; anything
 * driven by a hand-rolled clock (the orb, live bars) holds still. Compose's own tweens already
 * honour the animator scale; this is for code that animates by hand.
 */
val LocalReducedMotion = androidx.compose.runtime.staticCompositionLocalOf { false }
