package com.nova.agent.routines.triggers

import com.nova.agent.agent.AgentSession
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.PolicyContext
import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineRunner
import com.nova.agent.tools.ActionScope

/**
 * Runs a routine's steps on the trigger alone (the per-routine opt-in, TriggerFire.RunSimpleSteps).
 * Every step still goes through [executor] and ActionPolicy, with a context that says nobody is
 * there ([PolicyContext.unattended]); the policy then allows only plain SAFE steps on an unlocked
 * phone outside quiet hours. Nobody can answer, so every confirmation is a no, every question goes
 * unanswered and every cancel window counts as cancelled. The run uses a fresh session: no user
 * words, nothing learned. It doesn't go through run_routine (whose own-words check is for requests),
 * and it never calls Claude.
 */
class UnattendedRun(
    private val executor: ActionExecutor,
    private val runner: RoutineRunner,
    /** The live context with unattended = true; read at each step's decision. */
    private val context: () -> PolicyContext,
) {
    data class Result(val allDone: Boolean, val summary: String)

    private val host = object : InteractionHost {
        override fun policyContext(): PolicyContext = context().copy(unattended = true, speakerConfidence = 0f)
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String): Boolean = false
        override suspend fun cancelWindow(announcement: String): Boolean = false
    }

    suspend fun run(routine: Routine): Result {
        val session = AgentSession()
        val (outcome, allDone) = runner.runDetailed(routine, ActionScope(host, session) { name, input, stepHost ->
            executor.run(name, input, stepHost, session)
        })
        return Result(allDone, outcome.userSummary ?: outcome.text)
    }
}
