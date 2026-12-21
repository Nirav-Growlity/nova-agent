package com.nova.agent.context

import java.util.Locale

/**
 * A daily quiet window in minutes after midnight; it may run across midnight ("22:00-07:00").
 * Start and end can't be equal. Pure, unit-tested.
 */
data class QuietHours(val startMinute: Int, val endMinute: Int) {
    fun isQuiet(minuteOfDay: Int): Boolean =
        if (startMinute < endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute

    fun format(): String = "${hhmm(startMinute)}-${hhmm(endMinute)}"

    companion object {
        private val PATTERN = Regex("""^\s*(\d{1,2}):(\d{2})\s*(?:-|–|—|to)\s*(\d{1,2}):(\d{2})\s*$""", RegexOption.IGNORE_CASE)

        fun parse(text: String): QuietHours? {
            val m = PATTERN.find(text) ?: return null
            val (h1, m1, h2, m2) = m.destructured.toList().map { it.toInt() }
            if (h1 > 23 || h2 > 23 || m1 > 59 || m2 > 59) return null
            val q = QuietHours(h1 * 60 + m1, h2 * 60 + m2)
            return q.takeIf { it.startMinute != it.endMinute }
        }

        private fun hhmm(minute: Int) = String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)
    }
}
