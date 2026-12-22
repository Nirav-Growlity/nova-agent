package com.nova.agent.voice.wake

/** Frame-based wake word detector fed from Nova's own AudioCapture. */
interface WakeWordEngine {
    /** What the user has to say, e.g. "Hey Nova". */
    val keywordPhrase: String
    val sampleRate: Int
    val frameLength: Int

    /** Returns true when the wake word ends in this frame. Called on the mic thread. */
    fun process(frame: ShortArray): Boolean

    /** How sure the last detection was, 0–1, for the Debug log. */
    val lastScore: Float

    /** Forgets the audio so far. Call before listening again after a pause, with the mic stopped. */
    fun reset()

    fun release()
}
