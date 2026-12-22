package com.nova.agent.screen

import com.anthropic.client.AnthropicClient
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ToolResultBlockParam
import com.nova.agent.agent.ClaudeAgent
import com.nova.agent.agent.ClaudeClients
import com.nova.agent.agent.PlainText
import com.nova.agent.apps.InstalledApps
import com.nova.agent.apps.LaunchableApp
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.LockState
import com.nova.agent.core.NovaEvent
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.pipeline.PromptBroker
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.service.AccessibilitySwitch
import com.nova.agent.service.NovaAccessibilityService
import com.nova.agent.tools.ActionScope
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolRegistry
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The any-app loop (M5): observe the screen, let Claude pick one action, check it with
 * ActionPolicy (through its own ActionExecutor, same policy and same user), act, repeat.
 *
 * It runs inside one `use_app` call of the main agent, with its own prompt, tools and budget
 * ([TaskBudget]: 25 steps, 2 minutes), so ClaudeAgent's own 8-step limit stays as it is. While
 * it runs, the pocket-safety overlay is up, and any touch, key press, Stop tap, screen-off or
 * lock ends it at once.
 */
class ScreenAgent(
    private val clients: ClaudeClients,
    private val policy: ActionPolicy,
    private val lockState: LockState,
    private val apps: InstalledApps,
    private val log: EventLog,
    private val conversation: ConversationStore,
    /** open_app and ask_user, shared with the main agent. */
    private val sharedTools: List<NovaTool>,
    private val prompts: () -> PromptBroker,
    private val accessibility: AccessibilitySwitch<NovaAccessibilityService>,
) {
    private val systemBlocks = listOf(
        TextBlockParam.builder().text(ScreenPrompt.TEXT).cacheControl(CacheControlEphemeral.builder().build()).build()
    )

    suspend fun run(app: LaunchableApp?, task: String, scope: ActionScope): ToolOutcome {
        if (!accessibility.isEnabled && !accessibility.isAutomatic) {
            return ToolOutcome(
                "Not done: Nova's accessibility service is off, so it can't use other apps. Tell the user: " +
                    "\"Turn on Nova in the Setup tab, step 8, and I can do that.\"",
                isError = true,
            )
        }
        if (scope.session.stoppedByUser) {
            return ToolOutcome(
                "Skipped: the user already stopped Nova. Tell the user \"Stopped.\" and don't try again.",
                isError = true,
                status = OutcomeStatus.CANCELLED,
            )
        }
        lockedOutcome()?.let { return it }
        val anthropic = clients.get() ?: return ToolOutcome("No Claude API key.", isError = true)
        // On only for this task when the user allowed that, so payment apps work the rest of the time.
        return accessibility.withService { service ->
            // Checked again: turning the service on can take a few seconds.
            if (service != null) {
                lockedOutcome()
                    ?: withTimeoutOrNull(TaskBudget.MAX_TOTAL_MINUTES * 60_000) { drive(anthropic, service, app, task, scope) }
                    ?: limitReached(TaskBudget.Exceeded.Total(TaskBudget.MAX_TOTAL_MINUTES))
            }
            else ToolOutcome(
                "Not done: Android didn't turn on or connect Nova's accessibility service. Tell the user: " +
                    "\"Android hasn't started my accessibility service. Try again, or check Setup, step 8.\"",
                isError = true,
            )
        }
    }

    private fun lockedOutcome(): ToolOutcome? =
        if (lockState.isScreenOn && !lockState.isKeyguardShowing) null
        else ToolOutcome(
            "Not done: using an app needs the phone unlocked with the screen on. Tell the user: \"Unlock your phone and ask me again.\"",
            isError = true,
        )

    private suspend fun drive(
        anthropic: AnthropicClient,
        service: NovaAccessibilityService,
        app: LaunchableApp?,
        task: String,
        scope: ActionScope,
    ): ToolOutcome {
        var stopReason: String? = null
        var result: ToolOutcome? = null
        withContext(Dispatchers.Main) {
            coroutineScope {
                lateinit var job: Job
                val stop: (String) -> Unit = { why ->
                    // A touch after the task finished (before the overlay is gone) isn't a stop.
                    if (stopReason == null && result == null) {
                        stopReason = why
                        scope.session.markStoppedByUser() // here, so the overall time limit can't hide it
                        log.info("SCREEN stopped: $why")
                        job.cancel()
                    }
                }
                val overlay = ActingOverlay(service, prompts(), stop)
                job = launch { result = loop(anthropic, service, overlay, app, task, scope) }
                val watcher = launch {
                    while (isActive) {
                        delay(WATCH_MS)
                        if (!lockState.isScreenOn || lockState.isKeyguardShowing) stop("the screen turned off or locked")
                    }
                }
                service.beginDriving(overlay, stop)
                try {
                    job.join()
                } finally {
                    watcher.cancel()
                    service.endDriving()
                }
            }
        }
        stopReason?.let { why ->
            return ToolOutcome(
                "STOPPED: the user stopped Nova ($why). Nothing more was done. Tell the user \"Stopped.\" and don't try again.",
                isError = true,
                status = OutcomeStatus.CANCELLED,
            )
        }
        return result ?: ToolOutcome("The task ended without a result.", isError = true)
    }

    private suspend fun loop(
        anthropic: AnthropicClient,
        service: NovaAccessibilityService,
        overlay: ActingOverlay,
        app: LaunchableApp?,
        task: String,
        scope: ActionScope,
    ): ToolOutcome {
        val budget = TaskBudget()
        val screen = ScreenTask(ScreenDriver(service, apps)) { overlay.setStatus(it) }
        val registry = ToolRegistry(
            listOf(
                ReadScreenTool(screen), LookAtScreenTool(screen), TapTool(screen), TapPointTool(screen),
                TypeTextTool(screen), ScrollTool(screen), BackTool(screen), WaitForTool(screen),
            ) + sharedTools
        )
        val executor = ActionExecutor(registry, policy, { lockState.isDeviceLocked }, log, conversation)
        val host = BudgetedHost(scope.host, budget)
        log.info("SCREEN task: $task${app?.let { " (in ${it.label})" }.orEmpty()}")

        // Some apps (browsers, Flutter) only start describing their screen once a service is on.
        if (accessibility.isAutomatic) screen.driver.settle()
        if (app != null && screen.driver.snapshot().packageName != app.packageName) {
            overlay.setStatus("Opening ${app.label}")
            val opened = executor.run("open_app", mapOf("app_name" to app.label), host, scope.session)
            if (opened.isError) return opened
            waitForApp(screen.driver, app.packageName)
        }
        val first = screen.observe()
        if (first.isError) return first
        if (first.untrusted) scope.session.markUntrusted()

        val snap = screen.snapshot
        val playbook = Playbooks.select(app?.packageName ?: snap?.packageName, app?.label ?: snap?.appLabel, task)
        val history = mutableListOf(MessageParam.ofUser(firstMessage(task, playbook, first.text)))

        while (true) {
            budget.beginStep()?.let { return limitReached(it) }
            overlay.setStatus("Step ${budget.steps} of ${budget.maxSteps}")
            val response = withTimeoutOrNull(budget.remainingMillis) { call(anthropic, registry, history) }
                ?: return limitReached(TaskBudget.Exceeded.Time(budget.maxMillis / 1000))
            when (response.stopReason().orElse(null)) {
                StopReason.TOOL_USE -> {
                    history += response.toParam()
                    val (blocks, refused) = runTools(response, executor, host, scope)
                    history += MessageParam.ofUserOfContentBlockParams(blocks)
                    refused?.let { return it }
                }
                StopReason.PAUSE_TURN -> history += response.toParam()
                StopReason.REFUSAL -> return ToolOutcome("Not done: Claude declined this task.", isError = true)
                StopReason.MAX_TOKENS -> return ToolOutcome("Not done: the step was cut off. Tell the user it didn't work.", isError = true)
                else -> {
                    val text = PlainText.of(response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" "))
                    log.info("SCREEN done in ${budget.steps} steps, ${budget.elapsedMillis / 1000}s")
                    return ToolOutcome(
                        "Task finished in ${budget.steps} steps. Report (based on the app's screen): ${text.ifBlank { "done." }}",
                        untrusted = true,
                    )
                }
            }
        }
    }

    private fun firstMessage(task: String, playbook: Playbook?, screen: String): String = buildString {
        append("<task>").append(task).appendLine("</task>")
        playbook?.let { appendLine(Playbooks.render(it)) }
        append("<screen>\n").append(screen).append("\n</screen>")
    }

    private fun limitReached(exceeded: TaskBudget.Exceeded): ToolOutcome {
        log.info("SCREEN ${exceeded.reason}")
        return ToolOutcome(
            "STOPPED by Nova's ${exceeded.reason}; the task may be half done. Tell the user exactly: \"${exceeded.message}\"",
            isError = true,
        )
    }

    private suspend fun waitForApp(driver: ScreenDriver, packageName: String) {
        val deadline = System.currentTimeMillis() + APP_START_MS
        while (System.currentTimeMillis() < deadline) {
            if (driver.snapshot().packageName == packageName) {
                driver.settle()
                return
            }
            delay(200)
        }
    }

    private suspend fun call(anthropic: AnthropicClient, registry: ToolRegistry, history: List<MessageParam>): Message {
        val params = MessageCreateParams.builder()
            .model(ClaudeAgent.MODEL)
            .maxTokens(MAX_TOKENS)
            .systemOfTextBlockParams(systemBlocks)
            .apply { registry.definitions.forEach { addTool(it) } }
            .messages(history.toList())
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .cacheControl(CacheControlEphemeral.builder().build())
            .build()
        val start = System.nanoTime()
        val response = withContext(Dispatchers.IO) { anthropic.async().messages().create(params).await() }
        log.add(NovaEvent.Stage("claude (screen)", (System.nanoTime() - start) / 1_000_000))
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

    /**
     * Runs every tool_use in order. A REFUSED from the policy ends the task: the remaining calls
     * get "skipped" results (the API needs one per call) and the refusal goes back to the main agent.
     */
    private suspend fun runTools(
        response: Message,
        executor: ActionExecutor,
        host: InteractionHost,
        scope: ActionScope,
    ): Pair<List<ContentBlockParam>, ToolOutcome?> {
        var refused: ToolOutcome? = null
        val blocks = response.content().mapNotNull { it.toolUse().orElse(null) }.map { use ->
            val outcome = if (refused != null) {
                ToolOutcome("Skipped: the task was stopped.", isError = true)
            } else {
                @Suppress("UNCHECKED_CAST")
                val input = runCatching { use._input().convert(Map::class.java) as Map<*, *> }.getOrDefault(emptyMap<String, Any>())
                executor.run(use.name(), input, host, scope.session).also {
                    // Also after an action: "Tapped. Screen now: REFUSED …" (a payment app came up).
                    // The status says FORBIDDEN/DENIED; a read refusal inside "Screen now:" only has the text.
                    if (it.text.contains(REFUSED_MARK)) {
                        refused = if (it.status == OutcomeStatus.DENIED || it.status == OutcomeStatus.FORBIDDEN) it
                        else it.copy(status = OutcomeStatus.FORBIDDEN)
                    }
                }
            }
            ContentBlockParam.ofToolResult(toolResult(use.id(), outcome))
        }
        return blocks to refused
    }

    private fun toolResult(id: String, outcome: ToolOutcome): ToolResultBlockParam {
        val builder = ToolResultBlockParam.builder().toolUseId(id).isError(outcome.isError)
        val image = outcome.image ?: return builder.content(outcome.text).build()
        return builder.contentOfBlocks(
            listOf(
                ToolResultBlockParam.Content.Block.ofText(TextBlockParam.builder().text(outcome.text).build()),
                ToolResultBlockParam.Content.Block.ofImage(
                    ImageBlockParam.builder().source(
                        Base64ImageSource.builder()
                            .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
                            .data(Base64.getEncoder().encodeToString(image))
                            .build()
                    ).build()
                ),
            )
        ).build()
    }

    /** Waiting for the user's yes or answer doesn't count against the task's 2 minutes. */
    private class BudgetedHost(private val inner: InteractionHost, private val budget: TaskBudget) : InteractionHost by inner {
        override suspend fun confirm(prompt: String): Boolean = budget.whileWaitingForUser { inner.confirm(prompt) }
        override suspend fun askUser(question: String): String? = budget.whileWaitingForUser { inner.askUser(question) }
        override suspend fun cancelWindow(announcement: String): Boolean = budget.whileWaitingForUser { inner.cancelWindow(announcement) }
    }

    private companion object {
        const val MAX_TOKENS = 1024L
        const val WATCH_MS = 500L
        const val APP_START_MS = 5_000L
        /** Both ActionExecutor's policy refusals and the read gate start with this. */
        const val REFUSED_MARK = "REFUSED by the phone's safety policy"
    }
}
