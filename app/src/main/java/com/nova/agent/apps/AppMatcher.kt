package com.nova.agent.apps

import com.nova.agent.core.Fuzzy
import java.util.Locale
import kotlin.math.max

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
        // Two apps with the very same name: nobody could say which one they mean, so asking is no use.
        if (rivals.isNotEmpty() && rivals.all { it.app.label.equals(top.app.label, ignoreCase = true) }) return AppMatchResult.Unique(top)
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

    private fun compact(text: String) = Fuzzy.compact(text)
    private fun words(text: String) = Fuzzy.words(text)
    private fun similarity(a: String, b: String) = Fuzzy.similarity(a, b)
    private fun initials(words: List<String>) = words.joinToString("") { it.take(1) }

    private val GENERIC_PACKAGE_PARTS = setOf(
        "com", "org", "net", "android", "app", "apps", "mobile", "google", "client", "consumer", "main", "lite",
    )
}
