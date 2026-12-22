package com.nova.agent.voice.tts

/**
 * Cuts a reply into the pieces Nova synthesizes one at a time. The first piece starts playing
 * while the next is still being made, so pieces are whole sentences where possible (they sound
 * best) and long sentences are cut at a comma or a space. Pure and unit-tested.
 */
object SpeechText {
    /** A piece longer than this is cut, so the first sound never waits for a paragraph. */
    const val MAX_CHARS = 140
    /** "Done." alone sounds clipped and costs a full synthesis pass: join it to its neighbour. */
    const val MIN_CHARS = 12
    /**
     * A sentence shorter than this is over before the next one is made, which leaves a gap: on the
     * Nord 6 a piece takes about 0.3 s plus 0.4 s per second of speech. It takes the next one with
     * it, but only up to [JOINED_CHARS], so the first sound doesn't wait for a long neighbour.
     */
    const val SHORT_CHARS = 25
    const val JOINED_CHARS = 70

    /**
     * The most a first and a second piece may hold, in letters as spoken ("₹12,650" is long). The
     * listener waits for all of the first, and the second is made while the first plays. At two
     * thirds of its speed the Nord 6 needs about 0.5 s plus 0.6 s per second of speech.
     */
    private val EARLY_CHARS = listOf(60, 75)

    private val SPACES = Regex("\\s+")
    /** A pause before one of these sounds natural. */
    private val JOINERS = setOf("and", "but", "or", "so", "because", "with", "which", "while", "to", "from", "in", "on", "at", "for")
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "rd", "no", "vs", "etc", "e.g", "i.e", "approx", "rs", "smt", "shri",
    )

    fun split(text: String): List<String> {
        val pieces = sentences(text).flatMap(::cutLong)
        val out = mutableListOf<String>()
        for (p in pieces) {
            val last = out.lastOrNull()
            if (last != null && joins(last, p)) {
                out[out.lastIndex] = "$last $p"
            } else {
                out += p
            }
        }
        return startShort(out)
    }

    private fun startShort(pieces: List<String>): List<String> {
        val left = ArrayDeque(pieces)
        val out = mutableListOf<String>()
        for (limit in EARLY_CHARS) {
            val piece = left.removeFirstOrNull() ?: break
            val cut = earlyCut(piece, limit)
            if (cut == null) { out += piece; continue }
            out += piece.substring(0, cut)
            left.addFirst(piece.substring(cut + 1))
        }
        return out + left
    }

    /** The space to cut [piece] at so its start fits [limit]: after a comma, else before a joining word, else between two words. */
    private fun earlyCut(piece: String, limit: Int): Int? {
        if (SpokenText.of(piece).length <= limit) return null
        val spaces = piece.indices.filter { i ->
            piece[i] == ' ' && i >= MIN_CHARS && piece.length - i > MIN_CHARS && SpokenText.of(piece.substring(0, i)).length <= limit
        }
        return spaces.lastOrNull { piece[it - 1] in ",;:" }
            ?: spaces.lastOrNull { piece.substring(it + 1).substringBefore(' ').lowercase() in JOINERS }
            // "Rs 500" and "500 rupees" stay together. ("12,200 | to 12,650" above is a natural pause.)
            ?: spaces.lastOrNull { i ->
                piece.substring(0, i).substringAfterLast(' ').none(Char::isDigit) && piece.substring(i + 1).substringBefore(' ').none(Char::isDigit)
            }
    }

    private fun joins(last: String, next: String): Boolean {
        val joined = last.length + 1 + next.length
        if (last.length < MIN_CHARS || next.length < MIN_CHARS) return joined <= MAX_CHARS
        // A line without a full stop (a list) would run into the next one.
        return last.length < SHORT_CHARS && joined <= JOINED_CHARS && last.last() in ".!?…।\"'”’)"
    }

    private fun sentences(text: String): List<String> = text.lines()
        .map { it.replace(SPACES, " ").trim() }
        .filter { line -> line.any(Char::isLetterOrDigit) }
        .flatMap(::sentencesInLine)

    private fun sentencesInLine(line: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < line.length) {
            if (line[i] in ".!?…।") {
                var end = i + 1
                while (end < line.length && line[end] in ".!?…।\"'”’)") end++
                // "7.30", "nova.app" and "?!" mid-word have no space after them.
                val boundary = end == line.length || line[end] == ' '
                if (boundary && !(line[i] == '.' && end == i + 1 && isAbbreviation(line, start, i))) {
                    out += line.substring(start, end).trim()
                    start = end
                }
                i = end
            } else {
                i++
            }
        }
        if (start < line.length) out += line.substring(start).trim()
        // A stray "…" or closing quote has nothing to say.
        return out.filter { s -> s.any(Char::isLetterOrDigit) }
    }

    /** "Dr." and initials ("A. R. Rahman") end in a dot but don't end the sentence. */
    private fun isAbbreviation(line: String, start: Int, dot: Int): Boolean {
        if (dot == line.length - 1) return false
        val word = line.substring(start, dot).substringAfterLast(' ').trimStart('(', '"', '\'')
        return (word.length == 1 && word[0].isUpperCase() && word != "I") || word.lowercase() in ABBREVIATIONS
    }

    private fun cutLong(sentence: String): List<String> {
        val out = mutableListOf<String>()
        var rest = sentence
        while (rest.length > MAX_CHARS) {
            val window = rest.substring(0, MAX_CHARS)
            val clause = window.indices.lastOrNull { i -> window[i] in ",;:" && rest[i + 1] == ' ' && i >= MIN_CHARS }?.plus(1)
            val space = window.lastIndexOf(' ').takeIf { it >= MIN_CHARS }
            var cut = clause ?: space ?: MAX_CHARS
            if (rest[cut - 1].isHighSurrogate()) cut-- // never through the middle of a character
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }
}
