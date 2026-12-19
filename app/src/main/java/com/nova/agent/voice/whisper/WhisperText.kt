package com.nova.agent.voice.whisper

/**
 * Cleans Whisper's output. Whisper marks non-speech with tags like "[BLANK_AUDIO]" or
 * "(whispering)", and on near-silent audio it tends to invent stock phrases it saw in
 * training subtitles ("Thank you.", "Thanks for watching!"). Both mean "nothing was said".
 */
object WhisperText {
    private val TAGS = Regex("""\[[^\]]*\]|\([^)]*\)|\*[^*]*\*|♪+""")
    private val SPACES = Regex("""\s+""")
    private val PHANTOMS = setOf(
        "you",
        "thank you",
        "thanks for watching",
        "thank you for watching",
        "thank you so much for watching",
        "please subscribe",
        "subtitles by the amaraorg community",
    )

    /** The usable transcript, or null if nothing real was said. */
    fun clean(raw: String): String? {
        val text = raw.replace(TAGS, " ").replace(SPACES, " ").trim()
        if (text.isEmpty()) return null
        val bare = text.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.replace(SPACES, " ").trim()
        if (bare.isEmpty() || bare in PHANTOMS) return null
        return text
    }
}
