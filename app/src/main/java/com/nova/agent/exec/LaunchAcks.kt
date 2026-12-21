package com.nova.agent.exec

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android blocks a refused background activity start silently: startActivity returns, nothing
 * opens. So the ASSISTANT and OVERLAY paths start Nova's own [LaunchTrampolineActivity] with a
 * one-time id; the trampoline [claim]s it once it is really on screen (onResume) and only then starts
 * the target. ActivityLauncher [await]s the claim: none in time means the path was blocked and the
 * next one is tried. A claim after the timeout is refused, so the target never opens twice.
 * The claim is a compare-and-set, so "late" and "on time" can't both win. Unit-tested.
 */
class LaunchAcks {
    private enum class State { PENDING, CLAIMED, EXPIRED }

    private class Ticket {
        val state = AtomicReference(State.PENDING)
        val claimed = CompletableDeferred<Unit>()
    }

    private val ids = AtomicLong(System.nanoTime() and 0x7fff_ffff_ffffL)
    private val tickets = ConcurrentHashMap<Long, Ticket>()

    fun issue(): Long {
        val id = ids.incrementAndGet()
        tickets[id] = Ticket()
        return id
    }

    /** The trampoline is on screen. False (don't launch) if the id is unknown, used, or expired. */
    fun claim(id: Long): Boolean {
        val ticket = tickets[id] ?: return false
        if (!ticket.state.compareAndSet(State.PENDING, State.CLAIMED)) return false
        ticket.claimed.complete(Unit)
        return true
    }

    /** True if the trampoline claimed [id] within [timeoutMs]; otherwise the id expires. */
    suspend fun await(id: Long, timeoutMs: Long): Boolean {
        val ticket = tickets[id] ?: return false
        try {
            if (withTimeoutOrNull(timeoutMs) { ticket.claimed.await() } != null) return true
            // Timed out: expire it, unless the claim won the race just now.
            return !ticket.state.compareAndSet(State.PENDING, State.EXPIRED)
        } finally {
            tickets.remove(id)
        }
    }

    companion object {
        /** An allowed start resumes in well under a second; this leaves room for a slow phone. */
        const val TIMEOUT_MS = 2_000L
    }
}
