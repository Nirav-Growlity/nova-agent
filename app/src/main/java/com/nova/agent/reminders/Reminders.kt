package com.nova.agent.reminders

import com.nova.agent.core.Fuzzy
import com.nova.agent.core.LineEscape
import com.nova.agent.tools.ClockText
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One "remind me to … at …". [at] is wall-clock time, so 6 PM stays 6 PM in another time zone. */
data class Reminder(val id: String, val text: String, val at: LocalDateTime)

/** Reading, writing, describing and finding reminders. Pure, unit-tested. */
object Reminders {
    const val MAX = 100
    const val MAX_TEXT = 200
    /** Words people use around the reminder itself: "cancel my reminder about the milk". */
    private val FILLER = setOf("reminder", "reminders", "remind", "me", "my", "the", "a", "an", "to", "about", "for", "at", "on", "of", "that", "one")
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)

    /** One per line: id <tab> local time <tab> text, each field escaped. */
    fun encode(list: List<Reminder>): String = list.joinToString("\n") {
        listOf(it.id, it.at.toString(), it.text).joinToString("\t", transform = LineEscape::escape)
    }

    fun decode(text: String): List<Reminder> = text.lines().mapNotNull { line ->
        val parts = line.split('\t').map(LineEscape::unescape)
        if (parts.size != 3 || parts[0].isBlank() || parts[2].isBlank()) return@mapNotNull null
        runCatching { Reminder(parts[0], parts[2], LocalDateTime.parse(parts[1])) }.getOrNull()
    }

    fun millis(r: Reminder, zone: ZoneId): Long = r.at.atZone(zone).toInstant().toEpochMilli()

    /** "today at 6:00 PM", "tomorrow at 9:15 AM", "Thu 24 Dec at 7:00 AM". */
    fun whenText(at: LocalDateTime, today: LocalDate): String {
        val day = when (ChronoUnit.DAYS.between(today, at.toLocalDate())) {
            0L -> "today"
            1L -> "tomorrow"
            -1L -> "yesterday"
            else -> (if (at.year == today.year) DAY else DAY_YEAR).format(at)
        }
        return "$day at ${ClockText.time(at.hour, at.minute)}"
    }

    fun line(r: Reminder, today: LocalDate): String = "${whenText(r.at, today)}: ${r.text}"

    fun list(all: List<Reminder>, today: LocalDate): String =
        if (all.isEmpty()) "No reminders are set." else all.sortedBy { it.at }.joinToString("\n") { line(it, today) }

    /**
     * Reminders that contain every word of [words], in the text or the time ("milk", "the 6 pm
     * one"). An exact text match wins, so "call Mom" doesn't also mean "call Mom's doctor".
     */
    fun find(all: List<Reminder>, words: String, today: LocalDate): List<Reminder> {
        val exact = all.filter { Fuzzy.compact(it.text) == Fuzzy.compact(words) }
        if (exact.isNotEmpty()) return exact
        val wanted = Fuzzy.words(words).filterNot { it in FILLER }
        if (wanted.isEmpty()) return if (all.size == 1) all else emptyList()
        return all.filter { r ->
            val has = (Fuzzy.words(r.text) + Fuzzy.words(whenText(r.at, today))).toSet()
            wanted.all { it in has }
        }
    }
}
