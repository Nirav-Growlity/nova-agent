package com.nova.agent.pipeline

import java.util.Locale

/**
 * Deterministic yes / no / cancel detection for confirmations and the cancel window. Checked
 * across all N-best hypotheses; anything that sounds like "no" or "cancel" wins, to fail safe.
 *
 * A yes must be a plain yes. Nova listens right after asking, with an app open: its own question
 * coming back through the mic ("should I go ahead with…"), a voice in a video or the user talking
 * to someone else ("okay so today…") must not count.
 */
object Replies {
    private const val YES_WORDS = "yes|yeah|yep|yup|ya|sure|ok|okay|alright|confirm|confirmed|correct|right|haan|han|ha|haa|ji|theek|thik|bilkul|absolutely|definitely"
    private val yes = Regex("""\b(?:$YES_WORDS|go ahead|go for it|do it|please do|of course|kar do|bhej do|""" +
        """(?:send|book|post|share|delete|submit) (?:it|that|this|them))\b""")
    private val startsWithYes = Regex("""^(?:yes|yeah|yep|yup|sure|ok|okay|alright|haan|han|haa)\b""")
    private val no = Regex("""\b(no|not|nope|nah|don'?t|do not|negative|cancel|stop|wait|abort|never ?mind|nahi|nahin|nai|mat)\b""")
    private val cancel = Regex("""\b(cancel|stop|wait|abort|hold on|don'?t|do not|no|nope|never ?mind|nahi|nahin|ruko|mat)\b""")

    /** Words that may come with a yes ("yes please go ahead Nova"). */
    private val filler = setOf(
        "please", "nova", "hey", "it", "that", "thats", "that's", "this", "do", "go", "for", "ahead", "of", "course", "now",
        "and", "then", "fine", "good", "great", "perfect", "hai", "kar", "bhej", "sir", "you", "can", "i", "oh", "um", "uh", "hmm", "well",
        "to", "him", "her", "them", "send", "book", "delete", "post", "share", "submit",
    )

    /** The same few words in Hindi script, as some recognizers write them. */
    private val hindi = listOf(
        Regex("हाँ|हां|जी|ठीक है|ठीक|कर दो|भेज दो|बिल्कुल") to " haan ",
        Regex("नहीं|नही|मत|रुको|रुकिए") to " nahi ",
    )

    /** @param question what Nova asked; after a yes its words may be repeated ("yes, send it to Rahul"). */
    fun isYes(hypotheses: List<String>, question: String = ""): Boolean {
        val said = hypotheses.firstOrNull()?.let(::norm) ?: return false
        if (!yes.containsMatchIn(said) || isNo(hypotheses)) return false
        val asked = if (startsWithYes.containsMatchIn(said)) norm(question).split(' ').toSet() else emptySet()
        return said.split(' ').filter { it.isNotEmpty() }.all { it in filler || yesWord.matches(it) || it in asked }
    }

    fun isNo(hypotheses: List<String>): Boolean = hypotheses.any { no.containsMatchIn(norm(it)) }

    fun isCancel(hypotheses: List<String>): Boolean = hypotheses.any { cancel.containsMatchIn(norm(it)) }

    private fun norm(s: String) = hindi.fold(s.lowercase(Locale.ROOT)) { t, (word, latin) -> t.replace(word, latin) }
        .replace(Regex("[^a-z' ]"), " ").trim()

    private val yesWord = Regex(YES_WORDS)
}
