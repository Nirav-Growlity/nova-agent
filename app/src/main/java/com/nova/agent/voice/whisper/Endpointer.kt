package com.nova.agent.voice.whisper

/**
 * Decides, frame by frame, when the user has started and finished speaking. Used for
 * record-first listening (whisper mode), where no SpeechRecognizer is there to do it.
 *
 * The background level is learned while listening: it follows quieter frames down quickly and
 * creeps up slowly during pauses, so a fan switching on is absorbed but speech never is.
 */
class Endpointer(
    private val noSpeechTimeoutMs: Long,
    /** Background level already known (e.g. from the wake word's pre-roll); else the first frame. */
    initialFloorDb: Double? = null,
    private val params: Params = Params(),
) {
    data class Params(
        val speechAboveFloorDb: Double = 9.0,
        val minSpeechDb: Double = -62.0,
        /** Consecutive speech frames that count as "started talking" (≈100 ms). */
        val startFrames: Int = 3,
        /** Whispers have long gaps between words, so this is longer than a recognizer's default. */
        val endSilenceMs: Long = 1_000,
        val maxSpeechMs: Long = 12_000,
        val floorRiseDbPerSecond: Double = 2.0,
        /** Floor never goes below this, or a muted mic's zeros would make any noise "speech". */
        val minFloorDb: Double = -70.0,
    )

    enum class Status { WAITING, SPEAKING, DONE, NO_SPEECH }

    var status = Status.WAITING
        private set

    /** Total speech frames heard, for the "is there anything to transcribe" check. */
    var speechFrames = 0
        private set

    /** Elapsed time when speech started (the first of the start frames), or -1. */
    var speechStartMs = -1.0
        private set

    private var floor: Double? = initialFloorDb?.coerceAtLeast(params.minFloorDb)
    private var elapsedMs = 0.0
    private var run = 0
    private var silenceMs = 0.0

    /** Feeds one frame's level. Returns the status after it. */
    fun offer(db: Double, frameMs: Double): Status {
        if (status == Status.DONE || status == Status.NO_SPEECH) return status
        val start = elapsedMs
        elapsedMs += frameMs

        val currentFloor = floor ?: maxOf(db, params.minFloorDb).also { floor = it }
        val isSpeech = db > currentFloor + params.speechAboveFloorDb && db > params.minSpeechDb
        if (!isSpeech) {
            floor = if (db < currentFloor) {
                maxOf(params.minFloorDb, currentFloor + (db - currentFloor) * FLOOR_FALL)
            } else {
                minOf(db, currentFloor + params.floorRiseDbPerSecond * frameMs / 1000)
            }
        }
        if (isSpeech) speechFrames++

        when (status) {
            Status.WAITING -> {
                run = if (isSpeech) run + 1 else 0
                if (run >= params.startFrames) {
                    status = Status.SPEAKING
                    speechStartMs = start - (params.startFrames - 1) * frameMs
                    silenceMs = 0.0
                } else if (elapsedMs >= noSpeechTimeoutMs) {
                    status = Status.NO_SPEECH
                }
            }
            Status.SPEAKING -> {
                silenceMs = if (isSpeech) 0.0 else silenceMs + frameMs
                if (silenceMs >= params.endSilenceMs || elapsedMs - speechStartMs >= params.maxSpeechMs) status = Status.DONE
            }
            else -> Unit
        }
        return status
    }

    private companion object {
        /** Fraction of the gap closed per frame when the room gets quieter. */
        const val FLOOR_FALL = 0.3
    }
}
