package com.nova.agent.exec

import com.nova.agent.policy.PolicyContext

/** The pipeline's side of an interaction: how to reach the user on the current channel. */
interface InteractionHost {
    fun policyContext(): PolicyContext

    /**
     * Returns the user's answer (all speech hypotheses joined), or null if none came. [options] are
     * possible answers, shown as buttons where there is a screen.
     */
    suspend fun askUser(question: String, options: List<String> = emptyList()): String?

    /** Spoken "yes" / Yes button. False on "no", silence or timeout. */
    suspend fun confirm(prompt: String): Boolean

    /** Announce a non-instant action; false if the user says/taps "cancel" within ~3 s. */
    suspend fun cancelWindow(announcement: String): Boolean

    fun onActionEvent(text: String) {}

    /**
     * Nova is about to work inside another app. Until [appTaskEnded], questions can be answered by
     * voice, a tap or typing, whatever the request came in by. Call it while Nova is still in front.
     */
    suspend fun appTaskStarted() {}
    fun appTaskEnded() {}
}
