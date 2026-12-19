package com.nova.agent.pipeline

import java.util.Locale

/**
 * Deterministic yes / no / cancel detection for confirmations and the cancel window. Checked
 * across all N-best hypotheses; anything that sounds like "no" or "cancel" wins, to fail safe.
 */
object Replies {
    private val yes = Regex("""\b(yes|yeah|yep|yup|ya|sure|ok|okay|confirm|confirmed|correct|right|go ahead|do it|please do|haan|han|ha|haa|ji)\b""")
    private val no = Regex("""\b(no|nope|nah|don'?t|do not|negative|cancel|stop|wait|abort|never ?mind|nahi|nahin|nai|mat)\b""")
    private val cancel = Regex("""\b(cancel|stop|wait|abort|hold on|don'?t|do not|no|nope|never ?mind|nahi|nahin|ruko|mat)\b""")

    fun isYes(hypotheses: List<String>): Boolean =
        hypotheses.isNotEmpty() && yes.containsMatchIn(norm(hypotheses.first())) && !isNo(hypotheses)

    fun isNo(hypotheses: List<String>): Boolean = hypotheses.any { no.containsMatchIn(norm(it)) }

    fun isCancel(hypotheses: List<String>): Boolean = hypotheses.any { cancel.containsMatchIn(norm(it)) }

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z' ]"), " ")
}
