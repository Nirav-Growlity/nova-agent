package com.nova.agent.voice.wake

import com.nova.agent.voice.whisper.AudioFeatures

/**
 * What the mic heard between "Hey Nova" and the moment Nova listens (voice check, whisper check).
 * "Hey Nova navigate home" in one breath would otherwise lose "navigate". Pure and unit-tested.
 */
class HeldAudio(private val maxFrames: Int = 160) {
    private val frames = ArrayDeque<ShortArray>()

    /** Beyond the limit the oldest frames go: the newest words matter most. */
    @Synchronized fun add(frame: ShortArray) {
        if (frames.size == maxFrames) frames.removeFirst()
        frames.addLast(frame)
    }

    /** Hands over everything held, oldest first, and forgets it. */
    @Synchronized fun drain(): List<ShortArray> = frames.toList().also { frames.clear() }

    @Synchronized fun clear() = frames.clear()

    /**
     * True if the user is still talking: the last [TAIL_MS] are clearly louder than the quietest
     * part of [before] (the audio up to the wake word). The end of "Nova" itself must not count, so
     * too little audio after it is a no.
     */
    @Synchronized fun stillTalking(before: ShortArray, sampleRate: Int = 16_000): Boolean {
        val heldMs = frames.sumOf { it.size } * 1000L / sampleRate
        if (heldMs < TAIL_MS + PHRASE_END_MS || before.size < AudioFeatures.FRAME * 10) return false
        val room = (0..before.size - AudioFeatures.FRAME step AudioFeatures.FRAME)
            .map { AudioFeatures.dbfs(before.copyOfRange(it, it + AudioFeatures.FRAME)) }.sorted()
        val floor = room[room.size / 10]
        var tail = 0L
        val last = frames.asReversed().takeWhile { f -> (tail < TAIL_MS).also { tail += f.size * 1000L / sampleRate } }
        val levels = last.map { AudioFeatures.dbfs(it) }.sorted()
        return levels[levels.size / 2] > floor + ABOVE_ROOM_DB
    }

    private companion object {
        const val TAIL_MS = 200L
        const val PHRASE_END_MS = 100L
        const val ABOVE_ROOM_DB = 12.0
    }
}
