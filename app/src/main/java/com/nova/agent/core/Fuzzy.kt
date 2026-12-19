package com.nova.agent.core

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Text helpers shared by the app, contact and place matchers. Pure, unit-tested. */
object Fuzzy {
    /** Lowercase letters and digits only ("Whats App!" -> "whatsapp"). */
    fun compact(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** Lowercase words, splitting camelCase ("YouTube Music" -> [you, tube, music]). */
    fun words(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }

    /** 1 - normalised Levenshtein distance. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
    }

    fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val t = prev; prev = curr; curr = t
        }
        return prev[b.length]
    }
}
