package com.nova.agent.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ToolResultBlockParam
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.security.Secret
import com.nova.agent.security.SecretStore
import com.nova.agent.tools.ToolRegistry
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext

data class AgentReply(val text: String, val stopReason: String)

/**
 * Claude, called straight from the phone, with a manual tool-use loop so ActionExecutor (and
 * through it ActionPolicy and the user's confirmation) sits between Claude's request and any
 * action. Conversation history is kept for a few minutes so follow-ups have context.
 */
class ClaudeAgent(
    private val secrets: SecretStore,
    private val registry: ToolRegistry,
    private val executor: ActionExecutor,
    private val log: EventLog,
) {
    private var client: AnthropicClient? = null
    private var clientKeyHash = 0
    private val history = mutableListOf<MessageParam>()
    private var lastActivity = 0L
    /** What ActionPolicy must know about the whole session, not just one request. */
    val session = AgentSession()

    /** System prompt + tools, marked for prompt caching. Built once; never changes. */
    private val systemBlocks = listOf(
        TextBlockParam.builder()
            .text(SystemPrompt.TEXT)
            .cacheControl(CacheControlEphemeral.builder().build())
            .build()
    )

    fun resetConversation() {
        synchronized(history) { history.clear() }
        session.reset()
    }

    /**
     * @param userWords what the user said (all speech alternatives) or typed in this turn.
     * @param untrusted the turn carries text the user didn't write (shared content).
     */
    suspend fun run(userContent: String, userWords: List<String>, untrusted: Boolean, host: InteractionHost): AgentReply = withContext(Dispatchers.IO) {
        val anthropic = clientOrNull() ?: return@withContext AgentReply(
            "I need a Claude API key first. Add it in Nova's settings.", "no_api_key"
        )
        if (System.currentTimeMillis() - lastActivity > SESSION_TIMEOUT_MS) resetConversation()
        session.addUserWords(userWords)
        if (untrusted) session.markUntrusted()
        val rollbackTo = history.size
        history += MessageParam.ofUser(userContent)

        try {
            repeat(MAX_STEPS) {
                val response = call(anthropic)
                val stop = response.stopReason().orElse(null)

                when (stop) {
                    StopReason.TOOL_USE -> {
                        history += response.toParam()
                        history += MessageParam.ofUserOfContentBlockParams(runTools(response, host))
                    }
                    StopReason.REFUSAL -> {
                        // Don't keep a refused exchange in history; it would colour the next turns.
                        truncate(rollbackTo)
                        return@withContext AgentReply("Sorry, I can't help with that.", "refusal")
                    }
                    StopReason.MAX_TOKENS -> {
                        // A cut-off turn may end in a half-written tool call we must not run.
                        truncate(rollbackTo)
                        val partial = textOf(response)
                        return@withContext AgentReply(partial.ifBlank { "Sorry, that took too long. Please try again." }, "max_tokens")
                    }
                    StopReason.PAUSE_TURN -> history += response.toParam()
                    else -> {
                        // An end_turn can carry no content at all; an empty assistant message
                        // would make every later request in this session fail with a 400.
                        history += if (response.content().isEmpty()) {
                            MessageParam.ofAssistant("Done.")
                        } else {
                            response.toParam()
                        }
                        lastActivity = System.currentTimeMillis()
                        return@withContext AgentReply(textOf(response).ifBlank { "Done." }, stop?.toString() ?: "unknown")
                    }
                }
            }
            lastActivity = System.currentTimeMillis()
            truncate(rollbackTo)
            AgentReply("Sorry, I couldn't finish that.", "step_limit")
        } catch (e: Exception) {
            // Never leave a dangling user turn or an unanswered tool_use in history.
            truncate(rollbackTo)
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("Claude: ${e.javaClass.simpleName}: ${e.message}")
            AgentReply(errorMessage(e), "error")
        }
    }

    private suspend fun call(anthropic: AnthropicClient): Message {
        val params = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(MAX_TOKENS)
            .systemOfTextBlockParams(systemBlocks)
            .apply { registry.definitions.forEach { addTool(it) } }
            .messages(history.toList())
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            // Second breakpoint: cache the growing conversation so tool-loop round trips are cheap.
            .cacheControl(CacheControlEphemeral.builder().build())
            .build()
        val start = System.nanoTime()
        // The async client lets coroutine cancellation (user says "cancel") abort the request.
        val response = anthropic.async().messages().create(params).await()
        log.add(NovaEvent.Stage("claude", (System.nanoTime() - start) / 1_000_000))
        val usage = response.usage()
        log.add(
            NovaEvent.Claude(
                stopReason = response.stopReason().map { it.toString() }.orElse("?"),
                inputTokens = usage.inputTokens(),
                outputTokens = usage.outputTokens(),
                cacheRead = usage.cacheReadInputTokens().orElse(0L),
                cacheWrite = usage.cacheCreationInputTokens().orElse(0L),
            )
        )
        return response
    }

    /** Runs every tool_use block and returns all results in one user message, as the API expects. */
    private suspend fun runTools(response: Message, host: InteractionHost): List<ContentBlockParam> =
        response.content().mapNotNull { it.toolUse().orElse(null) }.map { use ->
            @Suppress("UNCHECKED_CAST")
            val input = runCatching { use._input().convert(Map::class.java) as Map<*, *> }.getOrDefault(emptyMap<String, Any>())
            // The host talks to SpeechRecognizer/TTS/UI state: run tools on the main thread.
            val outcome = withContext(Dispatchers.Main) { executor.run(use.name(), input, host, session) }
            ContentBlockParam.ofToolResult(
                ToolResultBlockParam.builder()
                    .toolUseId(use.id())
                    .content(outcome.text)
                    .isError(outcome.isError)
                    .build()
            )
        }

    private fun textOf(response: Message): String =
        PlainText.of(response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" "))

    private fun truncate(size: Int) {
        while (history.size > size) history.removeAt(history.lastIndex)
    }

    private suspend fun clientOrNull(): AnthropicClient? {
        val key = secrets.get(Secret.CLAUDE_API_KEY) ?: return null
        if (client == null || key.hashCode() != clientKeyHash) {
            client?.close()
            client = AnthropicOkHttpClient.builder()
                .apiKey(key)
                .timeout(Duration.ofSeconds(20))
                .maxRetries(1)
                .build()
            clientKeyHash = key.hashCode()
        }
        return client
    }

    private fun errorMessage(e: Exception): String = when (e) {
        is UnauthorizedException, is PermissionDeniedException -> "My Claude API key was rejected. Check it in settings."
        is RateLimitException -> "Claude is rate limiting me. Try again in a moment."
        is OverloadedException -> "Claude is overloaded right now. Try again shortly."
        is AnthropicServiceException -> "Claude returned an error (${e.statusCode()})."
        is AnthropicIoException -> "I can't reach Claude. Check your internet connection."
        else -> "Something went wrong talking to Claude."
    }

    /** Settings "Test Claude" button: a one-off request outside the conversation. */
    suspend fun ping(): String = withContext(Dispatchers.IO) {
        val anthropic = clientOrNull() ?: return@withContext "No API key saved."
        try {
            val start = System.currentTimeMillis()
            val response = anthropic.async().messages().create(
                MessageCreateParams.builder()
                    .model(MODEL)
                    .maxTokens(256)
                    .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                    .addUserMessage("Reply with just the word OK.")
                    .build()
            ).await()
            "Claude replied \"${textOf(response)}\" in ${System.currentTimeMillis() - start} ms ($MODEL)."
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            errorMessage(e)
        }
    }

    companion object {
        const val MODEL = "claude-haiku-5-5"
        private const val MAX_TOKENS = 2048L
        private const val MAX_STEPS = 8
        private const val SESSION_TIMEOUT_MS = 3 * 60_000L
    }
}
