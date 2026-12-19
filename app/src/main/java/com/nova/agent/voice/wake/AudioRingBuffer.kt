package com.nova.agent.voice.wake

/** Keeps the last few seconds of mic audio so the wake word itself can be speaker-verified. */
class AudioRingBuffer(capacitySamples: Int) {
    private val buffer = ShortArray(capacitySamples)
    private var writePos = 0
    private var filled = 0

    @Synchronized fun write(frame: ShortArray) {
        for (s in frame) {
            buffer[writePos] = s
            writePos = (writePos + 1) % buffer.size
        }
        filled = minOf(buffer.size, filled + frame.size)
    }

    @Synchronized fun snapshot(): ShortArray {
        val out = ShortArray(filled)
        val start = (writePos - filled + buffer.size) % buffer.size
        for (i in 0 until filled) out[i] = buffer[(start + i) % buffer.size]
        return out
    }

    @Synchronized fun clear() { writePos = 0; filled = 0 }
}
