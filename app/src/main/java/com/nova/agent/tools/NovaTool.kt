package com.nova.agent.tools

import com.anthropic.models.messages.Tool
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/**
 * What a tool sends back to Claude as its tool_result. [untrusted]: the text contains content
 * from other apps or people (notifications), which marks the session (see AgentSession).
 */
data class ToolOutcome(val text: String, val isError: Boolean = false, val untrusted: Boolean = false)

/** A tool turns Claude's input into one of these; ActionExecutor carries it out. */
sealed class ToolPlan {
    /** Do something on the phone. Always passes ActionPolicy before [execute] runs. */
    data class Action(
        val request: ActionRequest,
        /** Non-instant actions are announced and can be cancelled within ~3 s. Null = instant. */
        val cancelWindowAnnouncement: String?,
        val execute: suspend () -> ToolOutcome,
    ) : ToolPlan()

    /** Ask the user a question; their answer becomes the tool result. */
    data class AskUser(val question: String) : ToolPlan()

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
    fun int(key: String): Int? = when (val v = values[key]) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull()
        else -> null
    }
    override fun toString(): String = values.entries.joinToString(", ") { "${it.key}=${it.value}" }
}
