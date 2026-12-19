package com.nova.agent.agent

/**
 * Facts about the current Claude session (history lives ~3 minutes across interactions) that
 * ActionPolicy needs but no single request knows:
 * - whether untrusted text (notifications, shared content) has entered Claude's context, after
 *   which nothing may be learned, since that text could ask Nova to "remember" a false alias;
 * - what the user actually said or typed, so a learned correction must come from their own words.
 */
class AgentSession {
    @Volatile var untrustedContentSeen = false
        private set
    private val words = mutableListOf<String>()

    fun markUntrusted() { untrustedContentSeen = true }

    fun addUserWords(texts: List<String>) = synchronized(words) {
        words += texts.filter { it.isNotBlank() }
        while (words.size > MAX_WORDS) words.removeAt(0)
    }

    fun userWords(): List<String> = synchronized(words) { words.toList() }

    fun reset() {
        synchronized(words) { words.clear() }
        untrustedContentSeen = false
    }

    private companion object { const val MAX_WORDS = 100 }
}
