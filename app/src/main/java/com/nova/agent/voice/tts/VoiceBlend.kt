package com.nova.agent.voice.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A voice mixed from two of the model's own: [share] of [first], the rest of [second] (indices in `voice.bin`). */
data class Blend(val first: Int, val second: Int, val share: Float)

/**
 * Adds mixed voices to the model's `voice.bin`, so new ones need no download. A voice is two
 * tables of numbers (how it sounds, how it is paced); a weighted average of two voices is a voice
 * in between. Pure and unit-tested.
 *
 * File layout, little-endian: six int64 sizes (voices, 50, 256, voices, 8, 16), then every voice's
 * sound table, then every voice's pace table, as float32.
 */
object VoiceBlend {
    private const val HEADER = 6 * Long.SIZE_BYTES

    /** [voices] with [blends] appended in order; the first one gets the index right after the last own voice. */
    fun append(voices: ByteArray, blends: List<Blend>): ByteArray {
        val input = ByteBuffer.wrap(voices).order(ByteOrder.LITTLE_ENDIAN)
        require(voices.size >= HEADER) { "not a voice file" }
        val sizes = LongArray(6) { input.getLong(it * Long.SIZE_BYTES) }
        val count = sizes[0].toInt()
        val sound = (sizes[1] * sizes[2]).toInt()
        val pace = (sizes[4] * sizes[5]).toInt()
        require(count > 0 && sound > 0 && pace > 0 && sizes[3] == sizes[0] &&
            voices.size.toLong() == HEADER + sizes[0] * (sound + pace) * Float.SIZE_BYTES) { "unexpected voice file" }
        require(blends.all { it.first in 0 until count && it.second in 0 until count && it.share in 0f..1f }) { "unknown voice in a blend" }

        val out = ByteBuffer.allocate(voices.size + blends.size * (sound + pace) * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val total = (count + blends.size).toLong()
        sizes.forEachIndexed { i, size -> out.putLong(if (i == 0 || i == 3) total else size) }
        table(input, out, HEADER, count, sound, blends)
        table(input, out, HEADER + count * sound * Float.SIZE_BYTES, count, pace, blends)
        return out.array()
    }

    private fun table(input: ByteBuffer, out: ByteBuffer, start: Int, count: Int, length: Int, blends: List<Blend>) {
        fun at(voice: Int, i: Int) = input.getFloat(start + (voice * length + i) * Float.SIZE_BYTES)
        for (voice in 0 until count) for (i in 0 until length) out.putFloat(at(voice, i))
        for (b in blends) for (i in 0 until length) out.putFloat(b.share * at(b.first, i) + (1 - b.share) * at(b.second, i))
    }
}
