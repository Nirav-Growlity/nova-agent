package com.nova.agent.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskBudgetTest {

    private var now = 1_000L
    private fun budget() = TaskBudget(clock = { now })

    @Test fun `40 steps run, the 41st is refused with a spoken reason`() {
        val b = budget()
        repeat(40) { assertNull(b.beginStep()) }
        val over = b.beginStep()
        assertTrue(over is TaskBudget.Exceeded.Steps)
        assertEquals("That needed more than 40 steps, so I stopped. Check the screen to see how far I got.", over!!.message)
        assertEquals(40, b.steps)
    }

    @Test fun `four minutes of Nova's time ends the task`() {
        val b = budget()
        assertNull(b.beginStep())
        now += 239_999
        assertNull(b.beginStep())
        now += 1
        val over = b.beginStep()
        assertTrue(over is TaskBudget.Exceeded.Time)
        assertEquals("That took longer than 4 minutes, so I stopped. Check the screen to see how far I got.", over!!.message)
        assertEquals(0L, b.remainingMillis)
    }

    @Test fun `waiting for the user's yes doesn't count`() {
        val b = budget()
        now += 120_000
        b.whileWaitingForUser { now += 600_000 }
        assertEquals(120_000L, b.elapsedMillis)
        assertNull(b.check())
        now += 120_000
        assertTrue(b.check() is TaskBudget.Exceeded.Time)
    }

    @Test fun `pausing twice or resuming without a pause is harmless`() {
        val b = budget()
        b.resume()
        b.pause(); now += 1_000; b.pause(); now += 1_000
        b.resume()
        assertEquals(0L, b.elapsedMillis)
        now += 500
        assertEquals(500L, b.elapsedMillis)
    }

    @Test fun `the any-app budget is separate from the main agent's`() {
        assertEquals(40, TaskBudget.MAX_STEPS)
        assertEquals(240_000L, TaskBudget.MAX_MILLIS)
    }
}
