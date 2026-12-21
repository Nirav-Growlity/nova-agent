package com.nova.agent.exec

import com.nova.agent.agent.AgentSession
import com.nova.agent.core.ChatMessage
import com.nova.agent.core.ChatRole
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.LockState
import com.nova.agent.core.NovaEvent
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.PolicyDecision
import com.nova.agent.tools.ActionScope
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry

/**
 * Runs one tool call. Every action goes ActionPolicy -> (confirm) -> (cancel window) -> execute;
 * there is no other path to [ToolPlan.Action.execute].
 */
class ActionExecutor(
    private val registry: ToolRegistry,
    private val policy: ActionPolicy,
    private val lockState: LockState,
    private val log: EventLog,
    private val conversation: ConversationStore,
) {
    suspend fun run(toolName: String, input: Map<*, *>, host: InteractionHost, session: AgentSession): ToolOutcome {
        val tool = registry[toolName] ?: return ToolOutcome("Unknown tool $toolName", isError = true)
        val toolInput = ToolInput(input)
        log.add(NovaEvent.ToolCall(toolName, toolInput.toString()))
        conversation.add(ChatMessage(ChatRole.TOOL, "$toolName($toolInput)"))

        val outcome = when (val plan = tool.plan(toolInput)) {
            is ToolPlan.Answer -> plan.outcome
            is ToolPlan.AskUser -> {
                val answer = host.askUser(plan.question)
                if (answer == null) ToolOutcome("The user did not answer.")
                else ToolOutcome("The user answered: $answer").also { session.addUserWords(listOf(answer)) }
            }
            is ToolPlan.Action -> runAction(plan, host, session)
        }
        if (outcome.untrusted) session.markUntrusted()
        log.add(NovaEvent.ToolResult(toolName, if (outcome.untrusted) "(${outcome.text.length} chars of app content)" else outcome.text, outcome.isError))
        return outcome
    }

    private suspend fun runAction(plan: ToolPlan.Action, host: InteractionHost, session: AgentSession): ToolOutcome {
        val context = host.policyContext().copy(
            untrustedContentSeen = session.untrustedContentSeen,
            userWords = session.userWords(),
        )
        val decision = policy.evaluate(plan.request, context)
        log.add(NovaEvent.Policy(plan.request.summary, decision::class.simpleName.orEmpty(), decision.reason))
        conversation.add(ChatMessage(ChatRole.POLICY, "${decision::class.simpleName}: ${plan.request.summary} — ${decision.reason}"))

        when (decision) {
            is PolicyDecision.Deny -> return ToolOutcome(
                "REFUSED by the phone's safety policy (${decision.reason}). Tell the user exactly: \"${decision.message}\" " +
                    "Do not retry or look for another way to do it.",
                isError = true,
            )
            is PolicyDecision.Confirm -> {
                if (decision.requireUnlock && lockState.isDeviceLocked) {
                    return ToolOutcome(
                        "Not done: this needs the phone unlocked (${decision.reason}). Tell the user: \"${decision.unlockHint}\"",
                        isError = true,
                    )
                }
                if (!host.confirm(decision.prompt)) {
                    return ToolOutcome("The user did not confirm, so nothing was done. Acknowledge briefly.")
                }
            }
            is PolicyDecision.Allow -> Unit
        }

        plan.cancelWindowAnnouncement?.let { announcement ->
            if (!host.cancelWindow(announcement)) {
                return ToolOutcome("The user cancelled; nothing was done. Acknowledge with a word or two.")
            }
        }
        host.onActionEvent(plan.request.summary)
        return try {
            plan.execute(ActionScope(host, session))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // keep "Stop" / cancel working
        } catch (e: Exception) {
            ToolOutcome("Failed: ${e.message}", isError = true)
        }
    }
}
