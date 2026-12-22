package com.nova.agent.voice.wake

/**
 * Decides when the wake word network has to run at all. A quiet room costs only this loudness
 * check; anything clearly above the background opens the gate, which then stays open for
 * [Params.holdMs] after the last loud frame.
 *
 * It is deliberately easy to open: a false opening costs a little battery, a missed one costs a
 * wake word. The engine replays its lead-in buffer when the gate opens, so "Hey" isn't clipped.
 */
class SpeechGate(private val params: Params = Params()) {
    data class Params(
        val openAboveFloorDb: Double = 6.0,
        /** Quieter than this is never speech worth waking for (mic hiss). */
        val minDb: Double = -66.0,
        val holdMs: Double = 1_500.0,
        /** How fast the background estimate climbs, so a fan switching on closes the gate again. */
        val floorRiseDbPerSecond: Double = 1.5,
        val minFloorDb: Double = -80.0,
        /** Never assume a louder room than this at the start: the first frame may already be speech. */
        val startFloorDb: Double = -55.0,
    )

    enum class State { CLOSED, OPENED, OPEN }

    private var floor: Double? = null
    private var holdLeft = 0.0

    /** Feeds one frame's level. OPENED is returned once, on the frame that opened the gate. */
    fun offer(db: Double, frameMs: Double): State {
        val background = floor ?: db.coerceIn(params.minFloorDb, params.startFloorDb)
        val loud = db > background + params.openAboveFloorDb && db > params.minDb
        floor = if (db < background) maxOf(params.minFloorDb, background + (db - background) * FLOOR_FALL)
        else minOf(db, background + params.floorRiseDbPerSecond * frameMs / 1000)
        val wasOpen = holdLeft > 0
        holdLeft = if (loud) params.holdMs else (holdLeft - frameMs).coerceAtLeast(0.0)
        return when {
            holdLeft <= 0 -> State.CLOSED
            wasOpen -> State.OPEN
            else -> State.OPENED
        }
    }

    /** Closes the gate but keeps what it learned about the room. */
    fun close() { holdLeft = 0.0 }

    private companion object {
        const val FLOOR_FALL = 0.3
    }
}
