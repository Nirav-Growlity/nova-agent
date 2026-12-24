package com.nova.agent

import com.nova.agent.pipeline.Replies
import org.junit.Assert.assertEquals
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

    @Test fun `an announced action goes on only after silence or a fine`() {
        val sending = "Sending to Rahul."
        fun of(said: String, announced: String = sending) = Replies.objection(listOf(said), announced)
        listOf("cancel", "actually cancel that", "no", "not to Rahul", "nah", "wait", "stop it", "enough", "quiet", "don't").forEach {
            assertEquals(it, Replies.Objection.CANCEL, of(it))
        }
        listOf("okay", "yes", "okay thanks", "thank you", "good", "that's fine", "sending to Rahul", "Rahul").forEach {
            assertEquals(it, Replies.Objection.NONE, of(it))
        }
        listOf("actually", "to Priya", "send it to Priya instead", "Rahul Sharma", "what was that", "hey Nova", "Nova", "um", "oh", "well").forEach {
            assertEquals(it, Replies.Objection.UNCLEAR, of(it))
        }
        assertEquals(Replies.Objection.UNCLEAR, of("to Priya", "Sending to Priyanka."))
        // Nova's own words coming back are not a "don't", but a lone "no" always is one.
        assertEquals(Replies.Objection.NONE, of("no parking road", "Navigating to No Parking Road."))
        assertEquals(Replies.Objection.CANCEL, of("no", "Navigating to No Parking Road."))
    }

    @Test fun `only a stop word ends an interruption without a request`() {
        listOf("stop", "Stop.", "okay thanks", "thank you", "that's enough", "bas", "never mind", "cancel it", "Nova stop talking", "ok got it").forEach {
            assertTrue(it, Replies.isStop(listOf(it)))
        }
        listOf("stop the music", "no, play the other one", "thanks, now call Mom", "", "what about tomorrow", "cancel my alarm", "okay open maps", "it is you").forEach {
            assertFalse(it, Replies.isStop(listOf(it)))
        }
    }
}
