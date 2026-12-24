package com.nova.agent

import com.nova.agent.pipeline.Replies
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepliesTest {
    @Test fun yes() {
        listOf("yes", "Yeah", "yes please", "okay", "go ahead", "haan", "sure do it", "yes send it to him", "do it", "haan bhej do", "send it", "book it", "oh yes", "yes yes go ahead and send it",
            "\u0939\u093e\u0901", "\u0920\u0940\u0915 \u0939\u0948").forEach {
            assertTrue(it, Replies.isYes(listOf(it)))
        }
    }

    @Test fun `no or unclear is not yes`() {
        listOf("no", "don't", "wait", "nahi", "what", "", "yes no", "not now", "okay not that one", "\u0928\u0939\u0940\u0902").forEach {
            assertFalse(it, Replies.isYes(listOf(it)))
        }
        // any alternative sounding like "no" blocks a yes
        assertFalse(Replies.isYes(listOf("yes", "no")))
    }

    @Test fun `Nova's own question or a video in the app is not a yes`() {
        listOf(
            "should I go ahead with send in WhatsApp", "go ahead with confirm Uber Go in Uber", "sorry was that a yes or a no",
            "and that's the right way to do it folks", "yes and today we are going to look at the new phone",
            "okay so today we will cook", "yes mom I am coming home", "ok google", "yes delete the chat",
        ).forEach { assertFalse(it, Replies.isYes(listOf(it))) }
    }

    @Test fun `after a yes the words of the question may be repeated`() {
        val question = "Should I send \"On my way\" to Rahul in WhatsApp?"
        assertTrue(Replies.isYes(listOf("yes send it to Rahul"), question))
        assertTrue(Replies.isYes(listOf("okay turn on dark theme"), "Should I turn on \"Dark theme\" in Settings?"))
        assertFalse(Replies.isYes(listOf("yes mom I am coming home"), question))
        // Nova's own voice doesn't start with a yes.
        assertFalse(Replies.isYes(listOf("send on my way to Rahul in WhatsApp"), question))
    }

    @Test fun cancel() {
        listOf("cancel", "stop", "wait wait", "no", "don't", "hold on", "cancel it").forEach {
            assertTrue(it, Replies.isCancel(listOf(it)))
        }
        listOf("okay", "thanks", "", "go").forEach { assertFalse(it, Replies.isCancel(listOf(it))) }
    }
}
