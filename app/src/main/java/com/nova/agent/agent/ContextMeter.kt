package com.nova.agent.agent

/**
 * How big a conversation with Claude is, never guessed too low. Above 100,000 tokens Haiku costs
 * five times as much per token, so no request may get there: every caller checks [size] first.
 *
 * What Claude has already answered to is known exactly from the API's own count. What was added
 * since is counted as one token per UTF-8 byte: a token is never less than a byte, so the real
 * number can only be smaller.
 */
class ContextMeter(private val fixed: Long) {
    private var known = fixed
    private var added = 0L

    /** At most this many tokens would be sent now. */
    val size: Long get() = known + added

    /** The largest request so far, by the API's count. */
    var peak = 0L
        private set

    /** The conversation starts again from nothing (system prompt and tools stay). */
    fun startOver() {
        known = fixed
        added = 0
    }

    fun add(text: String) { added += bound(text) }

    fun addPicture(width: Int, height: Int) { added += pictureTokens(width, height) + BLOCK }

    /** After a reply: [input] is the whole request (cached parts too), and the reply joins the conversation. */
    fun counted(input: Long, output: Long) {
        known = input + output
        added = 0
        peak = maxOf(peak, input)
    }

    /** Back to an earlier [size], after the messages since were dropped. */
    fun backTo(size: Long) {
        known = size
        added = 0
    }

    companion object {
        /** No request may be larger, reply included. Kept clear of 100,000, where the price jumps. */
        const val HARD_LIMIT = 95_000L
        /** Names, ids and markup around one block. */
        private const val BLOCK = 60L

        fun bound(text: String): Long = text.toByteArray(Charsets.UTF_8).size + BLOCK

        /** One token per 28x28 pixels, rounded up both ways. */
        fun pictureTokens(width: Int, height: Int): Long = ((width + 27) / 28).toLong() * ((height + 27) / 28)

        /** [text] cut so that it adds at most [tokens]. */
        fun clip(text: String, tokens: Long): String {
            if (bound(text) <= tokens) return text
            var left = tokens - BLOCK - CUT.length - 2
            val end = text.indices.firstOrNull { i -> left -= if (text[i].code < 0x80) 1 else 3; left < 0 } ?: text.length
            return text.take(end) + CUT
        }

        private const val CUT = " … (cut: too long)"
    }
}
