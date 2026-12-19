package com.nova.agent

import com.nova.agent.pipeline.PendingPrompt
import com.nova.agent.pipeline.PromptAnswer
import com.nova.agent.pipeline.PromptBroker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBrokerTest {
    private val broker = PromptBroker()

    @Test
    fun staleNotificationButtonCannotConfirmANewerPrompt() {
        val old = broker.open(PendingPrompt.Confirm("Should I do A?"))
        broker.close(old)
        broker.open(PendingPrompt.Confirm("Should I do B?"))
        assertFalse(broker.answer(PromptAnswer.Yes, promptId = old.id))
    }

    @Test
    fun matchingIdConfirms() {
        val prompt = broker.open(PendingPrompt.Confirm("Should I?"))
        assertTrue(broker.answer(PromptAnswer.Yes, promptId = prompt.id))
    }

    @Test
    fun yesDoesNotAnswerACancelWindow() {
        broker.open(PendingPrompt.CancelWindow("Navigating.", deadlineMillis = 0))
        assertFalse(broker.answer(PromptAnswer.Yes))
        assertTrue(broker.answer(PromptAnswer.Cancel))
    }

    @Test
    fun typedTextOnlyCancelsTheWindowWhenItSaysCancel() {
        broker.open(PendingPrompt.CancelWindow("Navigating.", deadlineMillis = 0))
        assertFalse(broker.answerText("also play music"))
        assertTrue(broker.answerText("cancel"))
    }
}
