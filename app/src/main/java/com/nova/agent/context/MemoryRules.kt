package com.nova.agent.context

import com.nova.agent.core.ContextText
import com.nova.agent.core.Fuzzy
import com.nova.agent.policy.PaymentDenylist
import com.nova.agent.tools.CorrectionRules
import com.nova.agent.tools.MusicApp
import java.text.Normalizer

/**
 * What may be remembered, and in what form. Every way into memory (the remember tool, the Settings
 * editor) goes through [check], and [isSafeText] runs again before a fact is sent to Claude.
 * Phone numbers and secrets are refused, not redacted: they never reach the file. Pure, unit-tested.
 */
object MemoryRules {
    const val MAX_KEY = 40
    const val MAX_VALUE = 160
    const val NUMBERS_OR_SECRETS = "I don't keep phone numbers, PINs or passwords in memory."

    sealed class Verdict {
        data class Ok(val fact: Fact) : Verdict()

        /** [why] is for Claude and the log; [toUser] is what Nova says. */
        data class Refuse(val why: String, val toUser: String) : Verdict()
    }

    /** A run with this many digits is treated as a phone number. Indian PIN codes have 6. */
    const val PHONE_DIGITS = 8

    /**
     * Digits in any script (after NFKD) count as one number while they are joined only by spaces
     * (including no-break spaces), dashes of any kind, `. ( ) + / _`, invisible format characters,
     * or a comma directly between two digits ("98765,43210"). A comma followed by a space ends the
     * run, so "12, MG Road, 560034" is an address, not a number.
     */
    fun hasPhoneNumber(text: String): Boolean {
        val s = Normalizer.normalize(text, Normalizer.Form.NFKD)
        var digits = 0
        for ((i, c) in s.withIndex()) {
            when {
                c.isDigit() -> { digits++; if (digits >= PHONE_DIGITS) return true }
                Character.getType(c) == Character.FORMAT.toInt() -> Unit // zero-width characters
                digits > 0 && joinsDigits(c, s.getOrNull(i + 1)) -> Unit
                else -> digits = 0
            }
        }
        return false
    }

    private fun joinsDigits(c: Char, next: Char?): Boolean =
        c.isWhitespace() || Character.isSpaceChar(c) || Character.getType(c) == Character.DASH_PUNCTUATION.toInt() ||
            c in ".()+/_" || (c == ',' && next?.isDigit() == true)

    /** Words beyond the secret-field list that mark identity or banking numbers. Latin script only. */
    private val moreSecrets = listOf(
        """\baadhaa?r\b""", """\bpan\s+(card|number|no)\b""", """\baccount\s+(number|no)\b""", """\bifsc\b""",
        """\b(api|access)\s+key\b""", """\btoken\b""", """\bsecret\b""",
    ).map(::Regex)

    fun hasSecret(text: String): Boolean =
        PaymentDenylist.isSecretField(text) || PaymentDenylist.normalise(text).let { n -> moreSecrets.any { it.containsMatchIn(n) } }

    fun isSafeText(text: String): Boolean = !hasPhoneNumber(text) && !hasSecret(text)

    /** Validates and normalises one fact. [contactNames]: every contact's display name. */
    fun check(kind: FactKind, key: String, value: String, contactNames: List<String>, now: Long = 0L): Verdict {
        if (!isSafeText(key) || !isSafeText(value)) return refuse("the fact contains a phone number or a secret", NUMBERS_OR_SECRETS)
        val rawKey = key.trim()
        if (rawKey.length > MAX_KEY) return refuse("the name is longer than $MAX_KEY characters", "That name is too long to remember.")
        val cleanKey = ContextText.clean(rawKey, MAX_KEY)
        val cleanValue = ContextText.clean(value, MAX_VALUE)
        if (cleanKey.none { it.isLetter() }) return refuse("the name is empty", "I didn't catch what to call it.")
        if (cleanValue.isEmpty()) return refuse("the value is empty", "I didn't catch what to remember.")
        return when (kind) {
            FactKind.PLACE -> Verdict.Ok(Fact(kind, cleanKey, cleanValue, now))
            FactKind.PERSON -> person(cleanKey, cleanValue, contactNames, now)
            FactKind.PREFERENCE -> preference(cleanKey, cleanValue, now)
        }
    }

    private fun person(key: String, value: String, contactNames: List<String>, now: Long): Verdict {
        val names = contactNames.filterNot(ContactsSource::looksLikeNumber)
        val target = names.firstOrNull { Fuzzy.compact(it) == Fuzzy.compact(value) }
            ?: return refuse(
                "'$value' is not an exact contact name. Use the name exactly as listed in contacts.",
                "I can only remember people who are in your contacts.",
            )
        val alias = Facts.withoutMy(key)
        if (Fuzzy.compact(alias).length < 2) return refuse("the name is too short", "I didn't catch what to call them.")
        return when (val verdict = CorrectionRules.check(alias, target, names)) {
            is CorrectionRules.Verdict.Refuse -> refuse(verdict.why, "\"$alias\" already means someone else in your contacts, so I won't use it for $target.")
            is CorrectionRules.Verdict.Ok -> Verdict.Ok(Fact(FactKind.PERSON, key, verdict.name, now))
        }
    }

    private fun preference(key: String, value: String, now: Long): Verdict {
        val pref = Preference.of(key)
            ?: return refuse(
                "unknown preference '$key'; use music_app, nav_mode, reply_language or quiet_hours",
                "I can remember your music app, navigation mode, reply language or quiet hours.",
            )
        val normalised: String = when (pref) {
            Preference.MUSIC_APP -> MusicApp.entries.firstOrNull {
                Fuzzy.compact(it.key) == Fuzzy.compact(value) || Fuzzy.compact(it.label) == Fuzzy.compact(value)
            }?.key ?: return refuse(
                "unknown music app '$value'",
                "I can use YouTube Music, Spotify, JioSaavn, Gaana or Amazon Music.",
            )
            Preference.NAV_MODE -> NAV_MODES[Fuzzy.compact(value)]
                ?: return refuse("unknown travel mode '$value'", "I can navigate for driving, two-wheeler, walking or cycling.")
            Preference.REPLY_LANGUAGE -> value.takeIf { LANGUAGE.matches(it) }?.replaceFirstChar { it.uppercase() }
                ?: return refuse("'$value' is not a language name", "Tell me the language by name, like Hindi or Hinglish.")
            Preference.QUIET_HOURS -> QuietHours.parse(value)?.format()
                ?: return refuse("quiet hours must be HH:MM-HH:MM and not start and end at the same time", "Tell me quiet hours as a start and end time.")
        }
        return Verdict.Ok(Fact(FactKind.PREFERENCE, pref.key, normalised, now))
    }

    private val LANGUAGE = Regex("[A-Za-z][A-Za-z ]{1,19}")

    private val NAV_MODES: Map<String, String> = mapOf(
        "driving" to "driving", "drive" to "driving", "car" to "driving",
        "twowheeler" to "two_wheeler", "bike" to "two_wheeler", "motorbike" to "two_wheeler", "scooter" to "two_wheeler", "scooty" to "two_wheeler",
        "walking" to "walking", "walk" to "walking",
        "bicycling" to "bicycling", "cycling" to "bicycling", "cycle" to "bicycling", "bicycle" to "bicycling",
    )

    private fun refuse(why: String, toUser: String) = Verdict.Refuse(why, toUser)
}
