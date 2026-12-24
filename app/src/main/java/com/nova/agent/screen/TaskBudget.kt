package com.nova.agent.screen

/**
 * Limits for one "do this in an app" task, separate from ClaudeAgent's own step limit: at most
 * [maxSteps] observe→act rounds (one Claude call each) and [maxMillis] of Nova's own time. Time
 * spent waiting for the user (a confirmation or a question) doesn't count, or a slow "yes"
 * would use up the task.
 */
class TaskBudget(
    val maxSteps: Int = MAX_STEPS,
    val maxMillis: Long = MAX_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed class Exceeded(val message: String, val reason: String) {
        class Steps(max: Int) : Exceeded(
            "That needed more than $max steps, so I stopped. Check the screen to see how far I got.",
            "step limit ($max)",
        )
        class Time(seconds: Long) : Exceeded(
            "That took longer than ${seconds / 60} minutes, so I stopped. Check the screen to see how far I got.",
            "time limit (${seconds}s)",
        )
        class Total(minutes: Long) : Exceeded(
            "I waited more than $minutes minutes in all, so I stopped. Check the screen to see how far I got.",
            "total limit ($minutes min, waits included)",
        )
    }

    var steps = 0
        private set
    private var startedAt = clock()
    private var pausedAt: Long? = null
    private var pausedTotal = 0L

    /** Nova's own time so far, waits for the user excluded. */
    val elapsedMillis: Long
        get() = (pausedAt ?: clock()) - startedAt - pausedTotal

    /** Call before each Claude round. Returns why the task must stop, or null to go on. */
    fun beginStep(): Exceeded? {
        check()?.let { return it }
        if (steps >= maxSteps) return Exceeded.Steps(maxSteps)
        steps++
        return null
    }

    /** The time limit alone, for checks between steps (e.g. after a long wait_for). */
    fun check(): Exceeded? = if (elapsedMillis >= maxMillis) Exceeded.Time(maxMillis / 1000) else null

    val remainingMillis: Long get() = (maxMillis - elapsedMillis).coerceAtLeast(0)

    fun pause() {
        if (pausedAt == null) pausedAt = clock()
    }

    fun resume() {
        pausedAt?.let { pausedTotal += clock() - it }
        pausedAt = null
    }

    inline fun <T> whileWaitingForUser(block: () -> T): T {
        pause()
        try {
            return block()
        } finally {
            resume()
        }
    }

    companion object {
        /** Enough for a grocery list of about ten things (search, type, add for each). */
        const val MAX_STEPS = 40
        const val MAX_MILLIS = 4 * 60_000L
        /** Hard limit with waits for the user included: accessibility is on all this time. */
        const val MAX_TOTAL_MINUTES = 10L
    }
}
