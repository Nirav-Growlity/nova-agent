package com.nova.agent.tools

import com.anthropic.models.messages.Tool
import com.nova.agent.agent.AgentSession
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/**
 * What happened to a tool call, set by ActionExecutor (never parsed from text). A routine uses it
 * to decide whether to go on: FORBIDDEN, DENIED and CANCELLED stop it; the rest skip one step.
 */
enum class OutcomeStatus {
    /** The action ran (or a tool answered normally). */
    DONE,
    /** Nothing ran: the tool only answered (e.g. "which contact?") or asked the user something. */
    NOT_RUN,
    /** Refused by a FORBIDDEN rule: payment, secret field, guarded system screen. */
    FORBIDDEN,
    /** Refused by another policy rule (doubtful voice, typed while locked, untrusted content...). */
    DENIED,
    /** Needed an unlocked phone. */
    NEEDS_UNLOCK,
    /** The user said no (or didn't answer) to the confirmation. */
    DECLINED,
    /** The user cancelled in the cancel window, or stopped Nova. */
    CANCELLED,
    /** The action ran and failed. */
    FAILED,
}

/**
 * What a tool sends back to Claude as its tool_result. [untrusted]: the text contains content
 * from other apps or people (notifications, another app's screen), which marks the session (see
 * AgentSession). [image]: a JPEG screenshot sent with the text (M5 vision fallback).
 */
data class ToolOutcome(
    val text: String,
    val isError: Boolean = false,
    val untrusted: Boolean = false,
    val image: ByteArray? = null,
    val status: OutcomeStatus = OutcomeStatus.DONE,
    /** A plain sentence for the user when no Claude turn follows (Settings "Run now"). */
    val userSummary: String? = null,
    /** The sites a web search looked at, for the chat. */
    val sources: List<String> = emptyList(),
) {
    override fun equals(other: Any?): Boolean = other is ToolOutcome && text == other.text &&
        isError == other.isError && untrusted == other.untrusted && image.contentEquals(other.image) &&
        status == other.status && userSummary == other.userSummary && sources == other.sources
    override fun hashCode(): Int =
        (((text.hashCode() * 31 + isError.hashCode()) * 31 + untrusted.hashCode()) * 31 + status.hashCode()) * 31 + userSummary.hashCode()
}

/**
 * What an action may use while it runs, beyond its own inputs: the user on the current channel
 * (a nested task asks and confirms through it) and the session facts ActionPolicy relies on.
 * Most actions ignore it.
 */
class ActionScope(
    val host: InteractionHost,
    val session: AgentSession,
    /**
     * Runs another tool through the same ActionExecutor (policy, confirmation, cancel window), with
     * [host] in place of this action's host. A routine's steps use it; nothing else should.
     */
    val runTool: suspend (name: String, input: Map<String, Any>, host: InteractionHost) -> ToolOutcome =
        { _, _, _ -> ToolOutcome("Nested tools are not available here.", isError = true, status = OutcomeStatus.NOT_RUN) },
)

/** A tool turns Claude's input into one of these; ActionExecutor carries it out. */
sealed class ToolPlan {
    /** Do something on the phone. Always passes ActionPolicy before [execute] runs. */
    data class Action(
        val request: ActionRequest,
        /** Non-instant actions are announced and can be cancelled within ~3 s. Null = instant. */
        val cancelWindowAnnouncement: String?,
        val execute: suspend (ActionScope) -> ToolOutcome,
    ) : ToolPlan()

    /** Ask the user a question; their answer becomes the tool result. */
    data class AskUser(val question: String, val options: List<String> = emptyList()) : ToolPlan()

    /** Nothing to do on the phone; return this to Claude (e.g. "two apps match"). */
    data class Answer(val outcome: ToolOutcome) : ToolPlan()
}

/**
 * One capability Nova exposes to Claude: schema + policy tier + executor in one place, so
 * intent tools now and accessibility tools in M5 plug in the same way.
 */
interface NovaTool {
    val name: String
    val tier: ActionTier
    /** Strict JSON-schema tool definition sent to Claude. Must be byte-stable (prompt cache). */
    val definition: Tool
    suspend fun plan(input: ToolInput): ToolPlan
}

/** Typed access to a tool_use input map. */
class ToolInput(private val values: Map<*, *>) {
    /** Null when missing, blank, or only quote marks (Claude sometimes sends "\"\"" for "empty"). */
    fun string(key: String): String? =
        (values[key] as? String)?.trim()?.takeUnless { v -> v.all { it == '"' || it == '\'' } }
    fun boolean(key: String): Boolean? = when (val v = values[key]) {
        is Boolean -> v
        is String -> v.trim().lowercase().toBooleanStrictOrNull()
        else -> null
    }
    fun int(key: String): Int? = when (val v = values[key]) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull()
        else -> null
    }
    /** A list of texts, blanks dropped; empty when missing or not a list. */
    fun strings(key: String): List<String> =
        (values[key] as? List<*>)?.filterIsInstance<String>()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    /** A list of objects (create_routine's steps); null when missing or not a list. */
    fun objects(key: String): List<Map<*, *>>? = (values[key] as? List<*>)?.filterIsInstance<Map<*, *>>()
    override fun toString(): String = values.entries.joinToString(", ") { "${it.key}=${it.value}" }
}
