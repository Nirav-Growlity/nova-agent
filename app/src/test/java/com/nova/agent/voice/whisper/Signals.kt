package com.nova.agent.voice.whisper

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic test audio at 16 kHz. Deterministic (fixed seeds). */
object Signals {
    const val RATE = 16_000

    /** Voiced "speech": a 140 Hz pitch with harmonics, like a vowel. */
    fun voiced(seconds: Double, rmsDb: Double, f0: Double = 140.0): ShortArray {
        val n = (seconds * RATE).toInt()
        val raw = DoubleArray(n) { i ->
            (1..10).sumOf { k -> sin(2 * PI * f0 * k * i / RATE) / k }
        }
        return scale(raw, rmsDb)
    }

    /** Whisper-like: turbulent noise, no pitch. */
    fun whisper(seconds: Double, rmsDb: Double, seed: Int = 1): ShortArray {
        val random = Random(seed)
        val raw = DoubleArray((seconds * RATE).toInt()) { gaussian(random) }
        return scale(raw, rmsDb)
    }

    /** Room background. */
    fun silence(seconds: Double, rmsDb: Double = -70.0, seed: Int = 7) = whisper(seconds, rmsDb, seed)

    fun concat(vararg parts: ShortArray): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }

    fun frames(audio: ShortArray, size: Int = AudioFeatures.FRAME): List<ShortArray> =
        (0 until audio.size / size).map { audio.copyOfRange(it * size, (it + 1) * size) }

    private fun scale(raw: DoubleArray, rmsDb: Double): ShortArray {
        val rms = sqrt(raw.sumOf { it * it } / raw.size)
        val target = 32768 * 10.0.pow(rmsDb / 20)
        return ShortArray(raw.size) { (raw[it] / rms * target).coerceIn(-32768.0, 32767.0).toInt().toShort() }
    }

    /** Box–Muller, so the noise doesn't depend on java.util.Random's implementation. */
    private fun gaussian(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-12)
        val u2 = random.nextDouble()
        return sqrt(-2 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * PI * u2)
    }
}
