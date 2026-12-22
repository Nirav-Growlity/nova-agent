package com.nova.agent.voice.speaker

/**
 * Builds one voiceprint from live frames. Pure apart from the model behind [embedder].
 *
 * Every 3 s of speech becomes one embedding; the voiceprint is their average. Pieces that don't
 * sound like the rest (a cough, a door, someone talking in the background) are left out, and if too
 * few agree nothing is saved: a blurred voiceprint would match strangers better.
 */
class VoiceprintEnroller(private val embedder: VoiceEmbedder, private val pieces: Int = PIECES) {
    private val block = ShortArray(BLOCK)
    private var blockSize = 0
    private var speech = ShortArray(0)
    private val embeddings = mutableListOf<FloatArray>()

    val percent: Float
        get() = (100f * (embeddings.size + speech.size.toFloat() / PIECE).coerceAtMost(pieces.toFloat()) / pieces)

    val done: Boolean get() = embeddings.size >= pieces

    fun offer(frame: ShortArray) {
        var from = 0
        while (from < frame.size && !done) {
            val n = minOf(frame.size - from, BLOCK - blockSize)
            frame.copyInto(block, blockSize, from, from + n)
            blockSize += n
            from += n
            if (blockSize == BLOCK) {
                blockSize = 0
                speech += SpeechTrim.speechOnly(block)
                if (speech.size >= PIECE) {
                    embedder.embed(speech.copyOf(PIECE))?.let { embeddings += it }
                    speech = speech.copyOfRange(PIECE, speech.size)
                }
            }
        }
    }

    /** The voiceprint, or null if the recording wasn't one consistent voice. */
    fun finish(): VoiceprintFormat.Voiceprint? {
        if (!done) return null
        val agreeing = embeddings.filterIndexed { i, piece -> likeness(i, piece) >= AGREE }
        if (agreeing.size < embeddings.size * MIN_AGREEING) return null
        return Vectors.mean(agreeing)?.let { VoiceprintFormat.Voiceprint(embedder.modelId, it) }
    }

    /**
     * The median similarity of one piece to the others. Not its similarity to their average: when
     * two people record half each, every piece is still fairly close to the blend of both.
     */
    private fun likeness(index: Int, piece: FloatArray): Float {
        val others = embeddings.filterIndexed { i, _ -> i != index }.map { Vectors.cosine(piece, it) }
        if (others.isEmpty() || others.any { it.isNaN() }) return -1f
        return SpeakerScoring.lowQuantile(others, 0.5f)
    }

    companion object {
        /** 24 s of actual speech: about what Eagle asked for, and the sentences on screen last ~30 s. */
        const val PIECES = 8
        const val PIECE = 48_000
        /** 2 s: long enough for SpeechTrim to see both speech and a pause. */
        private const val BLOCK = 32_000
        /**
         * With 36 recorded voices, 97 % of one-person recordings pass and at most 0.3 % of 900
         * recordings mixed from two people do.
         */
        const val AGREE = 0.45f
        const val MIN_AGREEING = 0.75f
    }
}
