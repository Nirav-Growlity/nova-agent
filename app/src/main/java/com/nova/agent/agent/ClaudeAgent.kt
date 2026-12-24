package com.nova.agent.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ToolResultBlockParam
import com.nova.agent.core.ContextText
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.tools.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext

/** [sources]: the sites Nova looked at for a live answer, shown in the chat and never spoken. */
data class AgentReply(val text: String, val stopReason: String, val sources: List<String> = emptyList())

/**
 * Claude, called straight from the phone, with a manual tool-use loop so ActionExecutor (and
 * through it ActionPolicy and the user's confirmation) sits between Claude's request and any
 * action. Conversation history is kept for a few minutes so follow-ups have context.
 */
class ClaudeAgent(
    private val clients: ClaudeClients,
    private val registry: ToolRegistry,
    private val executor: ActionExecutor,
    private val log: EventLog,
) {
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

    /** The last few exchanges in plain words, to go on from when the conversation starts over. */
    private val recent = ArrayDeque<Pair<String, String>>()
    private val meter by lazy {
        ContextMeter(ContextMeter.bound(SystemPrompt.TEXT) + registry.definitions.sumOf { ContextMeter.bound(it.toString()) })
    }

    /** What the user cut short, for the next request. */
    private val interruption = Interruption()

    /** The user talked over the reply (or tapped it away) before it was fully spoken. */
    fun replyCutOff() = interruption.replyCutOff()

    fun resetConversation() {
        synchronized(history) { history.clear() }
        recent.clear()
        interruption.clear()
        meter.startOver()
        session.reset()
    }

    /**
     * Keeps every request well under 100,000 tokens: a long conversation starts over with only its
     * last exchanges. What ActionPolicy knows about the session (private or outside text was seen) stays.
     */
    private fun startOverIfLong(next: String) {
        if (history.isNotEmpty() && meter.size + ContextMeter.bound(next) <= RESTART_AT) return
        if (history.isNotEmpty()) log.info("Conversation starts over at ${meter.size} tokens")
        history.clear()
        meter.startOver()
    }

    private fun recap(): String = if (recent.isEmpty()) "" else recent.joinToString("\n", "<earlier>\n", "\n</earlier>\n") { (user, nova) ->
        "user: $user\nyou: $nova"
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
        session.beginTurn()
        session.addUserWords(userWords)
        if (untrusted) session.markPersonal()
        val asked = ContextMeter.clip(userContent, MAX_USER_TOKENS)
        startOverIfLong(asked)
        val rollbackTo = history.size
        val sizeBefore = meter.size
        val message = (if (history.isEmpty()) recap() else "") + interruption.note() + asked
        interruption.begin(userWords.firstOrNull().orEmpty())
        meter.add(message)
        history += MessageParam.ofUser(message)
        fun undo() {
            truncate(rollbackTo)
            meter.backTo(sizeBefore)
            interruption.failed()
            // The next request still belongs to this conversation, and to the note on what is already done.
            lastActivity = System.currentTimeMillis()
        }

        val sources = LinkedHashSet<String>()
        try {
            repeat(MAX_STEPS) {
                if (meter.size + MAX_TOKENS > ContextMeter.HARD_LIMIT) {
                    undo()
                    return@withContext AgentReply("Sorry, that was too much at once. Please ask for less.", "too_long")
                }
                val response = call(anthropic)
                val stop = response.stopReason().orElse(null)

                when (stop) {
                    StopReason.TOOL_USE -> {
                        history += response.toParam()
                        history += MessageParam.ofUserOfContentBlockParams(runTools(response, host, sources))
                    }
                    StopReason.REFUSAL -> {
                        // Don't keep a refused exchange in history; it would colour the next turns.
                        undo()
                        return@withContext AgentReply("Sorry, I can't help with that.", "refusal")
                    }
                    StopReason.MAX_TOKENS -> {
                        // A cut-off turn may end in a half-written tool call we must not run.
                        undo()
                        val partial = textOf(response)
                        return@withContext AgentReply(partial.ifBlank { "Sorry, that took too long. Please try again." }, "max_tokens", sources.toList())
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
                        interruption.settled()
                        val reply = textOf(response).ifBlank { "Done." }
                        recent.addLast(ContextText.clean(userWords.firstOrNull().orEmpty(), MAX_RECENT_CHARS) to ContextText.clean(reply, MAX_RECENT_CHARS))
                        while (recent.size > MAX_RECENT) recent.removeFirst()
                        return@withContext AgentReply(reply, stop?.toString() ?: "unknown", sources.toList())
                    }
                }
            }
            undo()
            AgentReply("Sorry, I couldn't finish that.", "step_limit")
        } catch (e: Exception) {
            // Never leave a dangling user turn or an unanswered tool_use in history.
            undo()
            if (e is kotlinx.coroutines.CancellationException) {
                interruption.cutShort()
                throw e
            }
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
        meter.counted(
            usage.inputTokens() + usage.cacheReadInputTokens().orElse(0L) + usage.cacheCreationInputTokens().orElse(0L),
            usage.outputTokens(),
        )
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
    private suspend fun runTools(response: Message, host: InteractionHost, sources: MutableSet<String>): List<ContentBlockParam> {
        val uses = response.content().mapNotNull { it.toolUse().orElse(null) }
        val watched = object : InteractionHost by host {
            override fun onActionEvent(text: String) { interruption.acting(); host.onActionEvent(text) }
        }
        return uses.map { use ->
            @Suppress("UNCHECKED_CAST")
            val input = runCatching { use._input().convert(Map::class.java) as Map<*, *> }.getOrDefault(emptyMap<String, Any>())
            // The host talks to SpeechRecognizer/TTS/UI state: run tools on the main thread.
            interruption.started(use.name(), input)
            val outcome = withContext(Dispatchers.Main) { executor.run(use.name(), input, watched, session) }
            interruption.finished(use.name(), outcome)
            sources += outcome.sources
            // Several results in one go share what is left, so together they still fit.
            val room = (ContextMeter.HARD_LIMIT - MAX_TOKENS - meter.size) / 2
            val text = ContextMeter.clip(outcome.text, room.coerceIn(MIN_RESULT_TOKENS, MAX_RESULT_TOKENS))
            meter.add(text)
            ContentBlockParam.ofToolResult(
                ToolResultBlockParam.builder()
                    .toolUseId(use.id())
                    .content(text)
                    .isError(outcome.isError)
                    .build()
            )
        }
    }

    private fun textOf(response: Message): String =
        PlainText.of(response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" "))

    private fun truncate(size: Int) {
        while (history.size > size) history.removeAt(history.lastIndex)
    }

    private suspend fun clientOrNull(): AnthropicClient? = clients.get()

    private fun errorMessage(e: Exception): String = ClaudeClients.errorMessage(e)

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
        /** A new turn starts the conversation over when it would begin above this. */
        private const val RESTART_AT = 50_000L
        private const val MAX_USER_TOKENS = 30_000L
        private const val MAX_RESULT_TOKENS = 20_000L
        private const val MIN_RESULT_TOKENS = 200L
        private const val MAX_RECENT = 4
        private const val MAX_RECENT_CHARS = 500
        private const val SESSION_TIMEOUT_MS = 3 * 60_000L
    }
}
