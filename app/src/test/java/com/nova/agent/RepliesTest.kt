package com.nova.agent

import com.nova.agent.pipeline.Replies
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepliesTest {
    @Test fun yes() {
        listOf("yes", "Yeah", "yes please", "okay", "go ahead", "haan", "sure do it").forEach {
            assertTrue(it, Replies.isYes(listOf(it)))
        }
    }

    @Test fun `no or unclear is not yes`() {
        listOf("no", "don't", "wait", "nahi", "what", "", "yes no").forEach {
            assertFalse(it, Replies.isYes(listOf(it)))
        }
        // any alternative sounding like "no" blocks a yes
        assertFalse(Replies.isYes(listOf("yes", "no")))
    }

    @Test fun cancel() {
        listOf("cancel", "stop", "wait wait", "no", "don't", "hold on", "cancel it").forEach {
            assertTrue(it, Replies.isCancel(listOf(it)))
        }
        listOf("okay", "thanks", "", "go").forEach { assertFalse(it, Replies.isCancel(listOf(it))) }
    }
}
