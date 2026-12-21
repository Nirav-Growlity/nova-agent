package com.nova.agent.exec

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A background start Android refuses fails silently. Nova starts its own trampoline instead, which
 * acks when it is really on screen; no ack in time means the path was blocked, and a late ack must
 * never launch (the next path has already been used).
 */
class LaunchAcksTest {
    @Test fun `an ack within the timeout confirms the start`() = runTest {
        val acks = LaunchAcks()
        val id = acks.issue()
        launch { delay(300); assertTrue(acks.claim(id)) }
        assertTrue(acks.await(id, LaunchAcks.TIMEOUT_MS))
    }

    @Test fun `no ack means the start was blocked, and a late ack is refused`() = runTest {
        val acks = LaunchAcks()
        val id = acks.issue()
        assertFalse(acks.await(id, LaunchAcks.TIMEOUT_MS))
        assertFalse("late: the trampoline must finish without launching", acks.claim(id))
    }

    @Test fun `an id is claimed once and unknown ids never launch`() = runTest {
        val acks = LaunchAcks()
        val id = acks.issue()
        val waiting = async { acks.await(id, LaunchAcks.TIMEOUT_MS) }
        assertTrue(acks.claim(id))
        assertFalse("a recreated trampoline can't launch twice", acks.claim(id))
        assertTrue(waiting.await())
        assertFalse(acks.claim(424242L))
    }

    @Test fun `an ack that arrived before anyone waited still counts`() = runTest {
        val acks = LaunchAcks()
        val id = acks.issue()
        assertTrue(acks.claim(id))
        assertTrue(acks.await(id, LaunchAcks.TIMEOUT_MS))
    }
}
