package com.nova.agent.voice.whisper

import kotlinx.coroutines.CompletableDeferred

/** One recorded utterance: raw PCM16 (never gain-adjusted) plus how much of it was speech. */
class Clip(val audio: ShortArray, val speechFrames: Int)

/**
 * Record-first listening: collects mic frames until the [Endpointer] says the user is done.
 * [offer] runs on the mic thread; the pipeline awaits [done]. Completes with null when nobody
 * spoke. Keeps [LEAD_MS] of audio before speech started and drops the rest of the wait.
 */
class ClipRecorder(
    private val endpointer: Endpointer,
    private val sampleRate: Int = 16_000,
    maxSeconds: Int = 20,
) {
    val done = CompletableDeferred<Clip?>()
    private val buffer = ShortArray(sampleRate * maxSeconds)
    private var size = 0
    @Volatile private var lastFrameNanos = System.nanoTime()

    /** How long since the mic last delivered a frame (a dead AudioRecord delivers nothing). */
    fun stalledMs(now: Long = System.nanoTime()): Long = (now - lastFrameNanos) / 1_000_000

    @Synchronized
    fun offer(frame: ShortArray) {
        lastFrameNanos = System.nanoTime()
        if (done.isCompleted) return
        val room = minOf(frame.size, buffer.size - size)
        frame.copyInto(buffer, size, 0, room)
        size += room
        val frameMs = frame.size * 1000.0 / sampleRate
        val status = endpointer.offer(AudioFeatures.dbfs(frame), frameMs)
        when {
            status == Endpointer.Status.NO_SPEECH -> done.complete(null)
            status == Endpointer.Status.DONE || size == buffer.size -> finish()
        }
    }

    /** Ends early (e.g. the caller's timeout): whatever was heard so far, if it had speech. */
    @Synchronized
    fun finishNow() {
        if (done.isCompleted) return
        if (endpointer.speechStartMs < 0) done.complete(null) else finish()
    }

    private fun finish() {
        val startMs = (endpointer.speechStartMs - LEAD_MS).coerceAtLeast(0.0)
        val from = ((startMs * sampleRate / 1000).toInt()).coerceIn(0, size)
        done.complete(Clip(buffer.copyOfRange(from, size), endpointer.speechFrames))
    }

    private companion object {
        const val LEAD_MS = 300.0
    }
}
