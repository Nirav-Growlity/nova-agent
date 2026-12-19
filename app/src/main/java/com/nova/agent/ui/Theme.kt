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
 * only lit thing on screen. Colour only ever means something:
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
    val textFaint = Color(0xFF7F828A)

    /** The chrome accent. Off-white, so the state colours below are the only colour in the UI. */
    val accent = text
    val onAccent = ink

    val slate = Color(0xFF5F646C)
    val tide = Color(0xFF9FD8E6)
    val ember = Color(0xFFE6C48F)
    val ok = Color(0xFF4CC38A)
    val danger = Color(0xFFE5484D)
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
    scrim = Color.Black,
)

/** Radius by size: chips 8, controls 10, small cards 12, cards 16, sheets 20. */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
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
    MaterialTheme(colorScheme = scheme, shapes = shapes, typography = typography) {
        CompositionLocalProvider(LocalRippleConfiguration provides ripple, content = content)
    }
}
