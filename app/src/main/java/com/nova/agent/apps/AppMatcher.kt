package com.nova.agent.apps

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class LaunchableApp(val label: String, val packageName: String)

data class AppMatch(val app: LaunchableApp, val score: Double, val why: String)

sealed class AppMatchResult {
    data class Unique(val match: AppMatch) : AppMatchResult()
    data class Ambiguous(val candidates: List<AppMatch>) : AppMatchResult()
    data class NotFound(val nearest: List<AppMatch>) : AppMatchResult()
}

/**
 * Fuzzy matching of a spoken/typed app name against installed launcher apps, using both the
 * label and the package name ("insta" -> Instagram, "yt" -> YouTube, "whats app" -> WhatsApp).
 * Pure Kotlin so it is unit-tested on the JVM.
 */
object AppMatcher {
    private const val MIN_SCORE = 0.6
    private const val CLEAR_WINNER_GAP = 0.08
    private const val STRONG = 0.85

    fun match(query: String, apps: List<LaunchableApp>): AppMatchResult {
        val q = compact(query)
        if (q.isEmpty()) return AppMatchResult.NotFound(emptyList())

        val scored = apps
            .map { score(query, q, it) }
            .sortedByDescending { it.score }

        val good = scored.filter { it.score >= MIN_SCORE }
        if (good.isEmpty()) return AppMatchResult.NotFound(scored.take(3).filter { it.score > 0.3 })

        val top = good.first()
        val rivals = good.drop(1).filter { top.score - it.score < CLEAR_WINNER_GAP }
        return when {
            rivals.isEmpty() && top.score >= STRONG -> AppMatchResult.Unique(top)
            rivals.isEmpty() && good.size == 1 -> AppMatchResult.Unique(top)
            rivals.isEmpty() && top.score - good[1].score >= 0.2 -> AppMatchResult.Unique(top)
            else -> AppMatchResult.Ambiguous((listOf(top) + rivals.ifEmpty { good.drop(1).take(2) }).take(5))
        }
    }

    private fun score(rawQuery: String, q: String, app: LaunchableApp): AppMatch {
        val label = compact(app.label)
        val words = words(app.label)
        val queryWords = words(rawQuery)
        val pkgParts = app.packageName.lowercase(Locale.ROOT).split('.', '_')
            .filter { it.length > 2 && it !in GENERIC_PACKAGE_PARTS }

        val candidates = buildList {
            if (label == q) add(1.0 to "exact label")
            if (label.startsWith(q) && q.length >= 2) add(0.9 - 0.1 * (1 - q.length.toDouble() / label.length) to "label prefix")
            if (words.any { it.startsWith(q) } && q.length >= 3) add(0.86 to "word prefix")
            if (queryWords.isNotEmpty() && queryWords.all { qw -> words.any { it.startsWith(qw) } }) add(0.88 to "all words")
            if (q.length in 2..5 && initials(words) == q) add(0.84 to "initials")
            if (pkgParts.any { it == q }) add(0.88 to "package name")
            if (q.length >= 3 && pkgParts.any { it.startsWith(q) }) add(0.8 to "package prefix")
            if (q.length >= 4 && label.contains(q)) add(0.75 to "label contains")
            val similarity = max(similarity(q, label), words.maxOfOrNull { similarity(q, it) } ?: 0.0)
            if (similarity >= 0.7) add(0.85 * similarity to "sounds like")
        }
        val best = candidates.maxByOrNull { it.first } ?: (0.0 to "none")
        return AppMatch(app, best.first, best.second)
    }

    /** Lowercase letters and digits only. */
    fun compact(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun words(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }

    private fun initials(words: List<String>) = words.joinToString("") { it.take(1) }

    /** 1 - normalised Levenshtein distance. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val longest = max(a.length, b.length)
        return 1.0 - levenshtein(a, b).toDouble() / longest
    }

    private fun levenshtein(a: String, b: String): Int {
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

    private val GENERIC_PACKAGE_PARTS = setOf(
        "com", "org", "net", "android", "app", "apps", "mobile", "google", "client", "consumer", "main", "lite",
    )
}
