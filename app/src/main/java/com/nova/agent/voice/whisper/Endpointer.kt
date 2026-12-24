package com.nova.agent.voice.whisper

/**
 * Decides, frame by frame, when the user has started and finished speaking, for clips Nova records itself.
 *
 * With a speech detector (the `odds` of [offer]) a frame counts when it sounds like speech *and*
 * is about as loud as the user has been so far: a fan isn't speech, and people talking further away
 * aren't the user. Without one it goes by loudness alone.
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
        // With a speech detector. Measured on 36 recorded sentences in noise (README, "Listening").
        val voiceOn: Float = 0.5f,
        val voiceOff: Float = 0.35f,
        val voiceAboveFloorDb: Double = 5.0,
        /** Quieter than the user by more than this = someone else, further away. */
        val belowUserDb: Double = 12.0,
        val voiceEndSilenceMs: Long = 900,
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

    private var voiced = false
    /** Frames of the room heard so far; the detector path trusts the floor only after a few. */
    private var roomFrames = if (initialFloorDb != null) ROOM_FRAMES else 0
    /** Levels of the user's own frames so far. */
    private val levels = ArrayList<Double>()

    /** Feeds one frame's level and, when known, how likely it is speech. Returns the status after it. */
    fun offer(db: Double, frameMs: Double, odds: Float? = null): Status {
        if (status == Status.DONE || status == Status.NO_SPEECH) return status
        val start = elapsedMs
        elapsedMs += frameMs

        val isSpeech = if (odds == null) louder(db, frameMs) else spoken(db, odds)
        if (isSpeech) speechFrames++

        when (status) {
            Status.WAITING -> {
                run = if (isSpeech) run + 1 else 0
                if (run >= params.startFrames) {
                    status = Status.SPEAKING
                    speechStartMs = start - (params.startFrames - 1) * frameMs
                    silenceMs = 0.0
                    levels += db
                } else if (elapsedMs >= noSpeechTimeoutMs && run == 0) {
                    status = Status.NO_SPEECH
                }
            }
            Status.SPEAKING -> {
                silenceMs = if (isSpeech) 0.0 else silenceMs + frameMs
                if (isSpeech) levels += db
                val end = if (odds == null) params.endSilenceMs else params.voiceEndSilenceMs
                if (silenceMs >= end || elapsedMs - speechStartMs >= params.maxSpeechMs) status = Status.DONE
            }
            else -> Unit
        }
        return status
    }

    private fun louder(db: Double, frameMs: Double): Boolean {
        val currentFloor = floor ?: maxOf(db, params.minFloorDb).also { floor = it }
        val isSpeech = db > currentFloor + params.speechAboveFloorDb && db > params.minSpeechDb
        if (!isSpeech) {
            floor = if (db < currentFloor) {
                maxOf(params.minFloorDb, currentFloor + (db - currentFloor) * FLOOR_FALL)
            } else {
                minOf(db, currentFloor + params.floorRiseDbPerSecond * frameMs / 1000)
            }
        }
        return isSpeech
    }

    private fun spoken(db: Double, odds: Float): Boolean {
        voiced = odds > params.voiceOn || (voiced && odds > params.voiceOff)
        val loudEnough = db > params.minSpeechDb && if (status == Status.SPEAKING) {
            db > AudioFeatures.quantile(levels, USER_LEVEL) - params.belowUserDb
        } else {
            roomFrames < ROOM_FRAMES || db > (floor ?: params.minFloorDb) + params.voiceAboveFloorDb
        }
        val isSpeech = voiced && loudEnough
        if (!isSpeech && status == Status.WAITING) {
            // The detector says this isn't the user, so the room level may follow it either way.
            val level = maxOf(db, params.minFloorDb)
            floor = floor?.let { it + (level - it) * ROOM_FOLLOW } ?: level
            roomFrames++
        }
        return isSpeech
    }

    private companion object {
        /** Fraction of the gap closed per frame when the room gets quieter. */
        const val FLOOR_FALL = 0.3
        /** The same with a speech detector, up and down (about a third of a second to settle). */
        const val ROOM_FOLLOW = 0.1
        const val ROOM_FRAMES = 8
        const val USER_LEVEL = 0.8
    }
}
