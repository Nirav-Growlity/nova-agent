package com.nova.agent.exec

import com.nova.agent.agent.AgentSession
import com.nova.agent.core.ChatMessage
import com.nova.agent.core.ChatRole
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.PolicyDecision
import com.nova.agent.tools.ActionScope
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry

/**
 * Runs one tool call. Every action goes ActionPolicy -> (confirm) -> (cancel window) -> execute;
 * there is no other path to [ToolPlan.Action.execute]. A routine's steps (M6) come back in here
 * through [ActionScope.runTool], so each step is checked exactly like a call from Claude.
 *
 * [deviceLocked] is read at decision time (LockState in the app, a fake in tests).
 */
class ActionExecutor(
    private val registry: ToolRegistry,
    private val policy: ActionPolicy,
    private val deviceLocked: () -> Boolean,
    private val log: EventLog,
    private val conversation: ConversationStore,
) {
    suspend fun run(toolName: String, input: Map<*, *>, host: InteractionHost, session: AgentSession): ToolOutcome {
        val tool = registry[toolName] ?: return ToolOutcome("Unknown tool $toolName", isError = true, status = OutcomeStatus.NOT_RUN)
        val toolInput = ToolInput(input)
        log.add(NovaEvent.ToolCall(toolName, toolInput.toString()))
        conversation.add(ChatMessage(ChatRole.TOOL, "$toolName($toolInput)"))

        val outcome = when (val plan = tool.plan(toolInput)) {
            is ToolPlan.Answer -> plan.outcome.let { if (it.status == OutcomeStatus.DONE) it.copy(status = OutcomeStatus.NOT_RUN) else it }
            is ToolPlan.AskUser -> {
                val answer = host.askUser(plan.question, plan.options)
                if (answer == null) ToolOutcome("The user did not answer.", status = OutcomeStatus.NOT_RUN)
                else ToolOutcome("The user answered: $answer", status = OutcomeStatus.NOT_RUN).also {
                    // An option the user only picked is Claude's wording (or the screen's), not the user's own words.
                    if (plan.options.none { option -> option.equals(answer.trim(), ignoreCase = true) }) session.addUserWords(listOf(answer))
                }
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
            personalContentSeen = session.personalContentSeen,
            userWords = session.userWords(),
            turnWords = session.turnWords(),
        )
        val decision = policy.evaluate(plan.request, context)
        log.add(NovaEvent.Policy(plan.request.summary, decision::class.simpleName.orEmpty(), decision.reason))
        conversation.add(ChatMessage(ChatRole.POLICY, "${decision::class.simpleName}: ${plan.request.summary} — ${decision.reason}"))

        when (decision) {
            is PolicyDecision.Deny -> return if (decision.nearby) ToolOutcome(
                "NOT DONE: that element has words about paying on or right next to it (${decision.reason}), so the phone didn't use it. " +
                    "If this is the step that pays or places the order, stop here and report. If not, use another element: " +
                    "the item's title or picture, its own Add button, or scroll so it stands alone.",
                isError = true,
                status = OutcomeStatus.FORBIDDEN,
                userSummary = decision.message,
            ) else ToolOutcome(
                "REFUSED by the phone's safety policy (${decision.reason}). Tell the user exactly: \"${decision.message}\" " +
                    "Do not retry or look for another way to do it.",
                isError = true,
                status = if (decision.forbidden) OutcomeStatus.FORBIDDEN else OutcomeStatus.DENIED,
                userSummary = decision.message,
            )
            is PolicyDecision.Confirm -> {
                if (decision.requireUnlock && deviceLocked()) {
                    return ToolOutcome(
                        "Not done: this needs the phone unlocked (${decision.reason}). Tell the user: \"${decision.unlockHint}\"",
                        isError = true,
                        status = OutcomeStatus.NEEDS_UNLOCK,
                        userSummary = decision.unlockHint,
                    )
                }
                if (!host.confirm(decision.prompt)) {
                    return ToolOutcome("The user did not confirm, so nothing was done. Acknowledge briefly.", status = OutcomeStatus.DECLINED)
                }
            }
            is PolicyDecision.Allow -> Unit
        }

        // A routine trigger running on its own (M7): nobody would see the cancel window, so an action
        // that announces itself first (navigation, a call) needs the user.
        if (context.unattended && plan.cancelWindowAnnouncement != null) {
            log.add(NovaEvent.Policy(plan.request.summary, "Deny", "routine trigger, nobody there: cancel window"))
            return ToolOutcome(
                "Not done: this step needs the user.", isError = true, status = OutcomeStatus.DENIED,
                userSummary = ActionPolicy.UNATTENDED_MESSAGE,
            )
        }

        plan.cancelWindowAnnouncement?.let { announcement ->
            if (!host.cancelWindow(announcement)) {
                return ToolOutcome("The user cancelled; nothing was done. Acknowledge with a word or two.", status = OutcomeStatus.CANCELLED)
            }
        }
        host.onActionEvent(plan.request.summary)
        val scope = ActionScope(host, session) { name, input, stepHost -> run(name, input, stepHost, session) }
        return try {
            plan.execute(scope).also {
                if (it.untrusted && plan.request.readsPersonalContent) session.markPersonal()
            }.let {
                if (it.status == OutcomeStatus.DONE && it.isError) it.copy(status = OutcomeStatus.FAILED) else it
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // keep "Stop" / cancel working
        } catch (e: Exception) {
            ToolOutcome("Failed: ${e.message}", isError = true, status = OutcomeStatus.FAILED)
        }
    }
}
