package com.nova.agent.policy

/**
 * Decides whether using a control on another app's screen is worth a question: only when it sends,
 * posts, deletes, books or the like. It looks at what the control itself says, so a product called
 * "Book of Tea" or a "Share" link further down the page doesn't turn every tap into a question.
 *
 * When the control says nothing useful (no words, or just "OK" or "Continue"), the words around it
 * decide instead: "OK" under "Delete this chat?" is a delete.
 */
object SensitiveActions {

    private const val VERBS =
        "send|post|publish|share|delete|remove|book|submit|confirm|transfer|uninstall|accept|subscribe|follow|call"
    private val verb = Regex("""\b($VERBS)\b""")

    /** Two-word actions whose first word alone is harmless ("Cancel" just closes things). */
    private val phrase = Regex(
        """\bcancel (?:my |this |the )?(?:order|ride|trip|booking|subscription|membership)\b|""" +
            """\brequest (?:a |an |my )?(?:ride|trip|cab|taxi|auto|bike|moto|uber)\b|""" +
            """\bclear (?:this |the |all |my |your )*(?:chats?|conversations?|messages|history|data|storage|call log)\b|""" +
            """\b(?:exit|leave) (?:this |the |and )*(?:group|channel|community|server|chat|club|team)\b|""" +
            // Not an address: "Block 5, Koramangala", "Block B".
            """^block\b(?! (?:no )?(?:\d+[a-z]?|[a-z]\d*)\b)|\bblock (?:this |the |a )?(?:user|contact|number|account|caller|sender|person)\b|\breport and block\b|""" +
            """\bempty (?:the |your )?(?:trash|bin|spam)\b|""" +
            """^(?:repost|retweet)\b|^reserve$|\breserve (?:now|a|my|this|the|table|seats?|room|spot)\b"""
    )

    /** Posts what is written; with nothing written yet, the same words only open a box to write in. */
    private val postsDraft = Regex("""^(?:post |add |send )?(?:a |your |my )?(?:reply|comment|tweet)\b""")

    /** The same verbs on a Hindi button, matched on the original script (normalise() keeps only Latin letters). */
    private val hindiVerb = Regex(PaymentDenylist.nfc(
        "(?<![\\p{L}\\p{M}])(?:भेजें|भेजे|भेजो|पोस्ट|शेयर|साझा|हटाएं|हटाएँ|हटाये|मिटाएं|मिटाएँ|डिलीट|बुक|सबमिट|जमा|पुष्टि|कन्फर्म|" +
            "ट्रांसफर|अनइंस्टॉल|स्वीकार|सब्सक्राइब|फॉलो|फ़ॉलो|कॉल)(?![\\p{L}\\p{M}])"
    ))

    /** "Yes, delete" and "Swipe to book" say what they do after these. */
    private val leadIn = Regex(
        """^(?:(?:yes|ok|okay|continue|proceed|please|and|to|tap|double|click|press|hold|swipe|slide)\s+)+"""
    )

    private val genericWords = setOf(
        "ok", "okay", "yes", "yeah", "sure", "continue", "proceed", "next", "done", "go", "got", "it", "i", "m", "im", "am",
        "agree", "allow", "finish", "save", "apply", "start", "button", "anyway", "and", "let", "s", "to", "slide", "swipe", "now", "here",
    )

    /** Quantity buttons. They have no letters, but everyone can read them. */
    private val steppers = setOf("+", "-", "\u2212", "\u2013", "\uFF0B")

    /** Uses of those verbs that change nothing outside the app's own page. */
    private val harmless = Regex(
        """\baccept (?:all |necessary |essential |optional )*cookies\b|\bpost (?:code|office)\b|""" +
            """\b(?:delete|remove) (?:the )?(?:text|search|query|input)$|""" + // the x in a text box
            """\bremove (?:this )?(?:item|items|filter|filters|coupon|one)\b|""" +
            """\bremove .*\bfrom (?:my |your |the )?(?:cart|bag|basket)\b"""
    )
    private val harmlessInShops = Regex(
        """^remove$|\bconfirm (?:my |your |this |the |delivery )*(?:location|address|selection|size)\b"""
    )

    /**
     * Shopping, grocery and food apps. "Remove" there takes something out of the cart, and
     * "Confirm location" picks where to deliver; in a ride app that could book the ride.
     */
    val shopPackages: Set<String> = setOf(
        "com.zeptoconsumerapp", "com.grofers.customerapp", "com.bigbasket.mobileapp", "in.swiggy.android.instamart",
        "in.swiggy.android", "in.swiggy.android.toing", "com.application.zomato",
        "in.amazon.mShop.android.shopping", "com.flipkart.android", "com.myntra.android",
    )

    /** The shops that only sell things. Swiggy and Zomato also book tables, so "Book · ₹99" is a command there. */
    val goodsPackages: Set<String> = shopPackages - setOf("in.swiggy.android", "in.swiggy.android.toing", "com.application.zomato")

    /**
     * @param own the words on the control itself.
     * @param button the control is a button, so a verb anywhere in a fairly short label counts.
     * @param around what is written near it, for a control that doesn't say what it does.
     */
    fun needsYes(own: List<String>, button: Boolean, around: List<String>, packageName: String?): Boolean {
        val shop = packageName in shopPackages
        val saying = own.filterNot(::saysNothing)
        if (saying.isEmpty()) return around.any { mentions(it, shop) }
        return saying.any { isCommand(it, button, shop) }
    }

    /** No words Nova can read, or only words that fit any button ("OK", "Continue"). */
    fun saysNothing(label: String): Boolean {
        if (label.trim() in steppers || hasHindiVerb(label)) return false
        val words = words(label)
        return words.none { w -> w.any { it in 'a'..'z' } } || words.all { it in genericWords }
    }

    /**
     * The label reads as "do this": it starts with [pattern], or it is short and contains it. A long
     * text is content (a product, a review, a chat, a song called "Call Me Maybe"), not a command,
     * unless it is on a button.
     */
    fun readsAsCommand(label: String, button: Boolean, pattern: (String) -> Int?): Boolean {
        val text = PaymentDenylist.normalise(label).replace(leadIn, "")
        val at = pattern(text) ?: return false
        val words = text.split(' ').size
        return if (button) at == 0 || words <= MAX_BUTTON_WORDS else words <= (if (at == 0) MAX_BUTTON_WORDS else MAX_COMMAND_WORDS)
    }

    /** The control would post a reply or comment, once one is written. */
    fun postsDraft(own: List<String>): Boolean = own.any { label -> readsAsCommand(label, button = true) { postsDraft.find(it)?.range?.first } }

    /** The verb the label asks for ("send"), for wording the question. Null when it has none. */
    fun verbOf(label: String): String? = verb.find(PaymentDenylist.normalise(label).replace(leadIn, ""))?.value

    private fun isCommand(label: String, button: Boolean, shop: Boolean): Boolean {
        if (hasHindiVerb(label)) return isShort(label)
        return readsAsCommand(label, button) { text ->
            val left = strip(text, shop)
            // Where it stands in the full text, so "Order Remove item" isn't judged by the leftovers.
            (verb.find(left) ?: phrase.find(left))?.let { if (left == text) it.range.first else text.indexOf(it.value) }
        }
    }

    private fun mentions(text: String, shop: Boolean): Boolean {
        if (hasHindiVerb(text)) return true
        val left = strip(PaymentDenylist.normalise(text), shop)
        return verb.containsMatchIn(left) || phrase.containsMatchIn(left)
    }

    private fun strip(text: String, shop: Boolean): String {
        val left = text.replace(harmless, " ")
        return (if (shop) left.replace(harmlessInShops, " ") else left).trim()
    }

    private fun hasHindiVerb(text: String) = hindiVerb.containsMatchIn(PaymentDenylist.nfc(text))

    /** Short enough to be a button, in any script. */
    fun isShort(label: String): Boolean = label.trim().split(Regex("\\s+")).size <= MAX_BUTTON_WORDS

    private fun words(label: String): List<String> = PaymentDenylist.normalise(label).split(' ').filter { it.isNotEmpty() }

    private const val MAX_COMMAND_WORDS = 4
    private const val MAX_BUTTON_WORDS = 8
}
