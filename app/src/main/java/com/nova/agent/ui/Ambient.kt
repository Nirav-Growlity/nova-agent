package com.nova.agent.ui

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nova.agent.pipeline.PipelineState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A clock in seconds that only invalidates drawing (read it inside a draw block, never in
 * composition). Freezes when the user turned animations off in Developer options / Accessibility.
 */
@Composable
fun rememberClock(): State<Float> {
    val context = LocalContext.current
    val t = remember { mutableFloatStateOf(0f) }
    val scale = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
    LaunchedEffect(scale) {
        if (scale == 0f) return@LaunchedEffect
        val start = androidx.compose.runtime.withFrameNanos { it }
        while (true) {
            androidx.compose.runtime.withFrameNanos { now -> t.floatValue = (now - start) / 1_000_000_000f }
        }
    }
    return t
}

/**
 * The backdrop behind every screen. Plain graphite while Nova rests or waits for the wake word.
 * When Nova is hearing you or working, one faint wash in the state's colour rises behind the orb
 * and settles again when it is done. Nothing loops: the wash only moves when the state changes.
 */
@Composable
fun AmbientBackground(state: PipelineState, modifier: Modifier = Modifier) {
    val accent by animateColorAsState(state.accent(), tween(600, easing = NovaEase), label = "bgAccent")
    val active by animateFloatAsState(
        if (state.isActive) 1f else 0f,
        tween(if (state.isActive) 500 else 900, easing = NovaEase),
        label = "bgActive",
    )

    Canvas(modifier.fillMaxSize()) {
        drawRect(Nova.night)
        if (active > 0.01f) {
            val center = Offset(size.width * 0.5f, size.height * 0.3f)
            val r = size.maxDimension * 0.6f
            drawCircle(
                Brush.radialGradient(
                    0f to accent.copy(alpha = 0.10f * active),
                    0.5f to accent.copy(alpha = 0.035f * active),
                    1f to Color.Transparent,
                    center = center,
                    radius = r,
                ),
                radius = r,
                center = center,
            )
        }
    }
}

/** Hearing you or working on something, as opposed to asleep or waiting for the wake word. */
private val PipelineState.isActive get() = this != PipelineState.STOPPED && this != PipelineState.IDLE_LISTENING

/**
 * Nova's face. One orb, five behaviours, all driven by the real pipeline state:
 * asleep (wake word off), breathing (waiting for the wake word), rippling (hearing you),
 * orbiting (thinking / acting) and pulsing (speaking).
 */
@Composable
fun VoiceOrb(state: PipelineState, size: Dp, modifier: Modifier = Modifier) {
    val accent by animateColorAsState(state.accent(), tween(700), label = "orbAccent")
    val energy by animateFloatAsState(state.energy(), tween(900), label = "orbEnergy")
    val hearing by animateFloatAsState(if (state in HEARING) 1f else 0f, tween(600), label = "hearing")
    val working by animateFloatAsState(if (state == PipelineState.THINKING || state == PipelineState.ACTING) 1f else 0f, tween(600), label = "working")
    val speaking by animateFloatAsState(if (state == PipelineState.SPEAKING) 1f else 0f, tween(500), label = "speaking")
    val awake by animateFloatAsState(if (state == PipelineState.STOPPED) 0f else 1f, tween(700, easing = NovaEase), label = "awake")
    val clock = rememberClock()

    Box(modifier.size(size)) {
        Canvas(Modifier.fillMaxSize()) {
            val t = clock.value
            val c = center
            val base = this.size.minDimension * 0.27f

            // A faint halo only while Nova is awake; asleep, the orb is just an object.
            drawCircle(
                Brush.radialGradient(
                    0f to accent.copy(alpha = 0.16f * awake),
                    1f to Color.Transparent,
                    center = c, radius = this.size.minDimension / 2f,
                ),
                radius = this.size.minDimension / 2f, center = c,
            )

            // Hearing: rings travel outward.
            if (hearing > 0.01f) {
                repeat(3) { i ->
                    val p = ((t * 0.55f + i / 3f) % 1f)
                    val r = base * (1.05f + 0.85f * p)
                    drawCircle(accent.copy(alpha = hearing * 0.45f * (1f - p)), r, c, style = Stroke(1.5.dp.toPx()))
                }
            }

            // Working: comet arcs orbit the orb.
            if (working > 0.01f) {
                val arcR = base * 1.32f
                repeat(2) { i ->
                    rotate(t * (110f + i * 70f) * (if (i == 0) 1f else -1f), c) {
                        drawArc(
                            Brush.sweepGradient(listOf(Color.Transparent, accent.copy(alpha = working * 0.9f)), c),
                            startAngle = 0f, sweepAngle = 110f - i * 30f, useCenter = false,
                            topLeft = Offset(c.x - arcR - i * 7.dp.toPx(), c.y - arcR - i * 7.dp.toPx()),
                            size = Size((arcR + i * 7.dp.toPx()) * 2, (arcR + i * 7.dp.toPx()) * 2),
                            style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }
            }

            // Core: a soft-edged blob whose outline moves with energy. Asleep it holds still;
            // waiting for the wake word it breathes slowly, because it really is listening.
            val wobble = (0.015f + 0.06f * energy) * awake + 0.07f * speaking * (0.5f + 0.5f * sin(t * 9f))
            val breathe = 1f + 0.03f * awake * sin(t * (1.1f + energy * 1.5f))
            val tt = t * awake
            val core = blob(c, base * breathe, wobble, tt * (0.6f + energy * 1.2f))
            // One hue, lit from above like a backlit gauge: no white specular, no gloss.
            drawPath(
                core,
                Brush.radialGradient(
                    0f to lerp(accent, Color.White, 0.18f),
                    0.6f to accent,
                    1f to lerp(accent, Nova.ink, 0.55f),
                    center = Offset(c.x, c.y - base * 0.45f),
                    radius = base * 1.7f,
                ),
            )
            // Contour lines, like the rings of an instrument dial.
            drawPath(blob(c, base * 0.72f * breathe, wobble * 1.4f, -tt * 0.9f + 1.7f), Nova.ink.copy(alpha = 0.18f), style = Stroke(1.dp.toPx()))
            drawPath(blob(c, base * 1.14f * breathe, wobble * 1.2f, tt * 0.7f + 3.1f), accent.copy(alpha = 0.30f * (0.3f + energy)), style = Stroke(1.dp.toPx()))
        }
    }
}

private val HEARING = setOf(PipelineState.TRANSCRIBING, PipelineState.VERIFYING, PipelineState.FOLLOW_UP, PipelineState.ENROLLING)

private fun blob(c: Offset, r: Float, wobble: Float, phase: Float): Path {
    val path = Path()
    val n = 72
    for (i in 0..n) {
        val a = (i.toFloat() / n) * 2f * PI.toFloat()
        val d = 1f + wobble * (sin(3 * a + phase) * 0.6f + sin(5 * a - phase * 1.3f) * 0.3f + sin(2 * a + phase * 0.7f) * 0.4f)
        val x = c.x + cos(a) * r * d
        val y = c.y + sin(a) * r * d
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

/** Small animated bars used for "live" indicators (recording, speaking). */
@Composable
fun LiveBars(color: Color, active: Boolean, modifier: Modifier = Modifier, bars: Int = 5) {
    val clock = rememberClock()
    val level by animateFloatAsState(if (active) 1f else 0.15f, tween(400), label = "bars")
    Canvas(modifier) {
        val t = clock.value
        val w = size.width / (bars * 2 - 1)
        repeat(bars) { i ->
            val h = size.height * (0.25f + 0.75f * level * (0.5f + 0.5f * sin(t * 7f + i * 1.3f)))
            drawLine(color, Offset(w * (i * 2 + 0.5f), (size.height - h) / 2), Offset(w * (i * 2 + 0.5f), (size.height + h) / 2), w, StrokeCap.Round)
        }
    }
}
