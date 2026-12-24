package com.nova.agent.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The two-note sounds Nova plays in Bluetooth earphones, as 16-bit mono samples. Pure, so it's
 * unit-tested.
 *
 * They start with silence: when the voice link has just come up, the phone and the earbuds need a
 * moment before any sound gets through, and a short beep played at once is over by then.
 */
object Chime {
    const val SAMPLE_RATE = 16_000
    const val LEAD_IN_MS = 350
    const val NOTE_MS = 140
    private const val FADE_MS = 10

    /** Rising: Nova is listening. */
    fun listening(quiet: Boolean) = notes(660.0, 880.0, quiet)

    /** Falling: Nova heard nothing and stopped. */
    fun giveUp(quiet: Boolean) = notes(660.0, 440.0, quiet)

    private fun notes(first: Double, second: Double, quiet: Boolean): ShortArray {
        val level = Short.MAX_VALUE * if (quiet) 0.12 else 0.7
        val lead = samples(LEAD_IN_MS)
        val note = samples(NOTE_MS)
        val fade = samples(FADE_MS)
        return ShortArray(lead + 2 * note) { i ->
            if (i < lead) return@ShortArray 0
            val at = (i - lead) % note
            val hz = if (i - lead < note) first else second
            // Fading each note in and out avoids clicks.
            val envelope = min(1.0, min(at, note - 1 - at) / fade.toDouble())
            (level * envelope * sin(2 * PI * hz * at / SAMPLE_RATE)).toInt().toShort()
        }
    }

    private fun samples(ms: Int) = SAMPLE_RATE * ms / 1000
}
