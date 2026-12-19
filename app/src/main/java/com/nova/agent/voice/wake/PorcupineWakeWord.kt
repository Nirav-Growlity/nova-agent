package com.nova.agent.voice.wake

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineException
import android.content.Context

/**
 * Porcupine (low-level API) so Nova owns the AudioRecord: the same frames can later feed
 * Eagle speaker verification (M2) and whisper detection (M3).
 *
 * Keyword selection: the first .ppn file in assets/keywords/ (your "Hey Nova" from the
 * Picovoice Console, preferring one with "nova" in its name); otherwise the built-in "Jarvis".
 */
class PorcupineWakeWord private constructor(
    private val porcupine: Porcupine,
    override val keywordPhrase: String,
) : WakeWordEngine {

    override val sampleRate: Int = porcupine.sampleRate
    override val frameLength: Int = porcupine.frameLength

    override fun process(frame: ShortArray): Boolean = try {
        porcupine.process(frame) >= 0
    } catch (e: PorcupineException) {
        false
    }

    override fun release() = porcupine.delete()

    companion object {
        const val KEYWORD_DIR = "keywords"
        val FALLBACK_KEYWORD = Porcupine.BuiltInKeyword.JARVIS

        /** Path of the custom keyword file inside assets, or null if there isn't one. */
        fun customKeywordAsset(context: Context): String? {
            val files = context.assets.list(KEYWORD_DIR).orEmpty().filter { it.endsWith(".ppn", ignoreCase = true) }
            val chosen = files.firstOrNull { it.contains("nova", ignoreCase = true) } ?: files.firstOrNull()
            return chosen?.let { "$KEYWORD_DIR/$it" }
        }

        fun describeKeyword(context: Context): String =
            customKeywordAsset(context)?.let { "Hey Nova (${it.substringAfterLast('/')})" }
                ?: "\"Jarvis\" (built-in fallback; add assets/keywords/hey_nova.ppn)"

        @Throws(PorcupineException::class)
        fun create(context: Context, accessKey: String, sensitivity: Float): PorcupineWakeWord {
            val custom = customKeywordAsset(context)
            val builder = Porcupine.Builder()
                .setAccessKey(accessKey)
                .setSensitivity(sensitivity.coerceIn(0f, 1f))
            if (custom != null) builder.setKeywordPath(custom) else builder.setKeyword(FALLBACK_KEYWORD)
            val phrase = if (custom != null) "Hey Nova" else "Jarvis"
            return PorcupineWakeWord(builder.build(context.applicationContext), phrase)
        }
    }
}
