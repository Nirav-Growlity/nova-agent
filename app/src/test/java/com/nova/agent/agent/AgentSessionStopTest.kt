package com.nova.agent.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSessionStopTest {
    @Test fun `a stop lasts for the turn and the next request clears it`() {
        val session = AgentSession()
        session.beginTurn()
        assertFalse(session.stoppedByUser)
        session.markStoppedByUser()
        assertTrue(session.stoppedByUser)
        session.beginTurn()
        assertFalse(session.stoppedByUser)
    }
}
