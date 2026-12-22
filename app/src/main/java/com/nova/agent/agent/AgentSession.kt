package com.nova.agent.agent

import java.util.concurrent.atomic.AtomicInteger

/**
 * Facts about the current Claude session (history lives ~3 minutes across interactions) that
 * ActionPolicy needs but no single request knows:
 * - whether untrusted text (notifications, shared content) has entered Claude's context, after
 *   which nothing may be learned, since that text could ask Nova to "remember" a false alias;
 * - what the user actually said or typed, so a learned correction must come from their own words;
 *   and what they said in the current request alone (a routine runs only if named in it, M6);
 * - whether that untrusted text was private (messages, another app's screen, shared content), so a
 *   web search built from it is asked about first; and how many searches this request has made.
 */
class AgentSession {
    @Volatile var untrustedContentSeen = false
        private set
    private val words = mutableListOf<String>()
    private val turn = mutableListOf<String>()

    fun markUntrusted() { untrustedContentSeen = true }

    @Volatile var personalContentSeen = false
        private set

    /** Private text the user didn't write: untrusted, and it must not leak into a web search. */
    fun markPersonal() {
        personalContentSeen = true
        markUntrusted()
    }

    private val searches = AtomicInteger()

    /** False once this request has used up its web searches. */
    fun takeSearch(): Boolean = searches.incrementAndGet() <= MAX_SEARCHES

    /** A new request starts: earlier requests' words no longer count as "this request". */
    fun beginTurn() {
        synchronized(words) { turn.clear() }
        stoppedByUser = false
        searches.set(0)
    }

    /** The user stopped an app task in this turn: no other app task may start until they ask again. */
    @Volatile var stoppedByUser = false
        private set

    fun markStoppedByUser() { stoppedByUser = true }

    fun addUserWords(texts: List<String>) = synchronized(words) {
        val kept = texts.filter { it.isNotBlank() }
        words += kept
        turn += kept
        while (words.size > MAX_WORDS) words.removeAt(0)
        while (turn.size > MAX_WORDS) turn.removeAt(0)
    }

    fun userWords(): List<String> = synchronized(words) { words.toList() }

    fun turnWords(): List<String> = synchronized(words) { turn.toList() }

    fun reset() {
        synchronized(words) { words.clear(); turn.clear() }
        untrustedContentSeen = false
        personalContentSeen = false
    }

    private companion object {
        const val MAX_WORDS = 100
        const val MAX_SEARCHES = 3
    }
}
