package com.nova.agent.context

import com.nova.agent.core.Fuzzy

/** One notification as Nova reads it out. */
data class NotificationItem(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAtMs: Long,
)

/**
 * Turns notifications into text for Claude. Pure, unit-tested.
 *
 * Before anything leaves the phone, phone-number-like runs (9+ digits, e.g. an unsaved sender)
 * become "[number hidden]", and when a notification talks about an OTP, PIN, passcode or
 * verification code, every 4-8 digit run in it becomes "[code hidden]". Hiding an amount or an
 * order number by mistake is fine; reading out a login code or a number is not.
 */
object NotificationDigest {
    const val MAX_ITEMS = 10
    const val MAX_TEXT = 300
    const val CODE_HIDDEN = "[code hidden]"
    const val NUMBER_HIDDEN = "[number hidden]"

    private val codeWords = Regex(
        "\\b(otp|one[- ]?time|verification|verify|passcode|password|pin|cvv|code|2fa|login|auth)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val digitRun = Regex("(?<![\\d])\\d(?:[ -]?\\d){3,7}(?![\\d])")
    /** 9+ digits: every real mobile/landline with its area code, but not a dd-mm-yyyy date. */
    private val phoneNumber = Regex("(?<![\\d])[+(]?\\d(?:[ \\t\\u00A0()-]{0,2}\\d){8,}(?![\\d])")

    fun redact(text: String): String {
        val noNumbers = phoneNumber.replace(text, NUMBER_HIDDEN)
        return if (codeWords.containsMatchIn(noNumbers)) digitRun.replace(noNumbers, CODE_HIDDEN) else noNumbers
    }

    /** Keeps notifications from the app the user named (fuzzy: "whatsapp", "gmail"); blank = all. */
    fun filterByApp(items: List<NotificationItem>, app: String?): List<NotificationItem> {
        val q = app?.let(Fuzzy::compact).orEmpty()
        if (q.isEmpty()) return items
        return items.filter {
            val label = Fuzzy.compact(it.appLabel)
            label.contains(q) || q.contains(label) || Fuzzy.similarity(q, label) >= 0.75
        }
    }

    fun format(items: List<NotificationItem>, nowMs: Long): String {
        val newest = items.sortedByDescending { it.postedAtMs }.take(MAX_ITEMS)
        return newest.joinToString("\n") { item ->
            // Title and text are checked together: "Your OTP" in the title, the digits in the text.
            val combined = redact("${item.title.replace('\n', ' ')}\n${item.text}")
            val title = combined.substringBefore('\n').trim()
            val text = combined.substringAfter('\n').trim().replace(Regex("\\s+"), " ").take(MAX_TEXT)
            "- ${item.appLabel} · ${age(nowMs - item.postedAtMs)}" +
                (if (title.isNotEmpty()) " · $title" else "") +
                (if (text.isNotEmpty()) ": $text" else "")
        }
    }

    fun age(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(0)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} d ago"
        }
    }
}
