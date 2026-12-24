package com.nova.agent.pipeline

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed class PromptAnswer {
    data class Text(val text: String) : PromptAnswer()
    data object Yes : PromptAnswer()
    data object No : PromptAnswer()
    data object Cancel : PromptAnswer()
}

/** A question Nova is waiting on. Any surface (chat, floating input, notification, voice) can answer. */
sealed class PendingPrompt(val text: String) {
    /** Lets a notification button prove it was drawn for *this* prompt, not an earlier one. */
    val id: Int = nextId.incrementAndGet()
    internal val answer = CompletableDeferred<PromptAnswer>()
    /** True while the mic is open for the answer, so the screen can say so. */
    val listening = MutableStateFlow(false)

    /** [options]: possible answers to show as buttons. */
    class Question(text: String, val options: List<String> = emptyList()) : PendingPrompt(text)
    class Confirm(text: String) : PendingPrompt(text)
    class CancelWindow(text: String, val deadlineMillis: Long) : PendingPrompt(text)

    private companion object {
        val nextId = AtomicInteger()
    }
}

class PromptBroker {
    private val _pending = MutableStateFlow<PendingPrompt?>(null)
    val pending: StateFlow<PendingPrompt?> = _pending

    fun <P : PendingPrompt> open(prompt: P): P { _pending.value = prompt; return prompt }

    fun close(prompt: PendingPrompt) {
        if (_pending.value === prompt) _pending.value = null
    }

    /**
     * Button presses (Yes / No / Cancel). [promptId] comes from notification buttons, which can
     * outlive their prompt; a stale "Yes" must never confirm a newer question.
     */
    fun answer(answer: PromptAnswer, promptId: Int? = null): Boolean {
        val prompt = _pending.value ?: return false
        if (promptId != null && promptId != prompt.id) return false
        val fits = when (answer) {
            PromptAnswer.Yes, PromptAnswer.No -> prompt is PendingPrompt.Confirm
            PromptAnswer.Cancel -> true
            is PromptAnswer.Text -> prompt is PendingPrompt.Question
        }
        return fits && prompt.answer.complete(answer)
    }

    /** Typed text: consumed if it answers the open prompt, otherwise it is a new request. */
    fun answerText(text: String): Boolean {
        val prompt = _pending.value ?: return false
        val answer = when (prompt) {
            is PendingPrompt.Question -> PromptAnswer.Text(text)
            is PendingPrompt.Confirm -> when {
                Replies.isNo(listOf(text)) -> PromptAnswer.No
                Replies.isYes(listOf(text), prompt.text) -> PromptAnswer.Yes
                else -> PromptAnswer.No
            }
            is PendingPrompt.CancelWindow -> if (Replies.isCancel(listOf(text))) PromptAnswer.Cancel else return false
        }
        return prompt.answer.complete(answer)
    }
}
