package com.nova.agent.routines.triggers

import java.security.SecureRandom

/**
 * One-time tokens for "… is ready. Tap to run." notifications. A token names the routine to run,
 * works once, and expires after [EXPIRY_MS]; tapping the notification again, opening the tap
 * activity from Recents or recreating it can't run the routine twice. Tokens are stored (not just
 * in memory) because OxygenOS often kills Nova between the notification and the tap.
 * Pure apart from [Store], unit-tested.
 */
class ReadyTokens(private val store: Store, private val clock: () -> Long = System::currentTimeMillis) {
    interface Store {
        fun all(): Map<String, String>
        fun put(key: String, value: String)
        fun remove(key: String)
    }

    private val random = SecureRandom()

    @Synchronized
    fun issue(routineId: String): String {
        val now = clock()
        // Old ones go when a new one is made, so the store stays small.
        store.all().forEach { (k, v) -> if (expired(v, now)) store.remove(k) }
        val bytes = ByteArray(24).also(random::nextBytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        store.put(token, "$now|$routineId")
        return token
    }

    /** The routine id, once; null if the token is unknown, used or expired. */
    @Synchronized
    fun claim(token: String): String? {
        val value = store.all()[token] ?: return null
        store.remove(token)
        if (expired(value, clock())) return null
        return value.substringAfter('|').takeIf { it.isNotEmpty() }
    }

    private fun expired(value: String, now: Long): Boolean {
        val at = value.substringBefore('|').toLongOrNull() ?: return true
        return now - at > EXPIRY_MS || now < at - CLOCK_SLACK_MS
    }

    companion object {
        const val EXPIRY_MS = 2 * 60 * 60_000L
        private const val CLOCK_SLACK_MS = 60 * 60_000L
    }
}
