package com.nova.agent.voice.speaker

import com.nova.agent.voice.whisper.AudioFeatures

/**
 * Cuts pauses out of a clip, so an embedding describes the voice and not the room. By loudness
 * only: a pitch test would throw whispers away.
 */
object SpeechTrim {
    /** 20 ms at 16 kHz. */
    const val FRAME = 320

    /** The speech in [audio], or an empty array when nothing stands out from the background. */
    fun speechOnly(audio: ShortArray): ShortArray {
        val levels = List(audio.size / FRAME) { AudioFeatures.dbfs(audio, it * FRAME, FRAME) }
        if (levels.isEmpty()) return ShortArray(0)
        val loud = AudioFeatures.quantile(levels, LOUD_QUANTILE)
        val floor = AudioFeatures.quantile(levels, FLOOR_QUANTILE)
        // Speech always has dips; a level that hardly moves is a fan, a hum or silence.
        if (loud - floor < MIN_RANGE_DB) return ShortArray(0)
        val cut = maxOf(loud - RANGE_DB, floor + ABOVE_FLOOR_DB, MIN_DB)
        val kept = levels.indices.filter { levels[it] > cut }
        val out = ShortArray(kept.size * FRAME)
        kept.forEachIndexed { i, frame -> audio.copyInto(out, i * FRAME, frame * FRAME, (frame + 1) * FRAME) }
        return out
    }

    private const val LOUD_QUANTILE = 0.9
    private const val FLOOR_QUANTILE = 0.05
    private const val MIN_RANGE_DB = 8.0
    private const val RANGE_DB = 30.0
    private const val ABOVE_FLOOR_DB = 4.0
    private const val MIN_DB = -65.0
}
