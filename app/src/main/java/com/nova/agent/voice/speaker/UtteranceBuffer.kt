package com.nova.agent.voice.speaker

/**
 * Collects mic frames for a later voice check, up to [maxSamples]. Frames past the limit are
 * dropped, keeping the start of the utterance, where the command is.
 * Written on the mic thread, read after capture stops.
 */
class UtteranceBuffer(private val maxSamples: Int) {
    private val data = ShortArray(maxSamples)
    private var size = 0

    @Synchronized fun append(frame: ShortArray) {
        val n = minOf(frame.size, maxSamples - size)
        if (n <= 0) return
        frame.copyInto(data, destinationOffset = size, endIndex = n)
        size += n
    }

    @Synchronized fun toArray(): ShortArray = data.copyOf(size)
}
