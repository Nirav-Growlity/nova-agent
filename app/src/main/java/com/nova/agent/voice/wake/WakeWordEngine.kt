package com.nova.agent.voice.wake

/** Frame-based wake word detector fed from Nova's own AudioCapture. */
interface WakeWordEngine {
    /** What the user has to say, e.g. "Hey Nova" or the built-in fallback. */
    val keywordPhrase: String
    val sampleRate: Int
    val frameLength: Int

    /** Returns true when the wake word ends in this frame. Called on the mic thread. */
    fun process(frame: ShortArray): Boolean

    fun release()
}
