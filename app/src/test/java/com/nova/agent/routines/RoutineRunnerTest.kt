package com.nova.agent.routines

import com.nova.agent.agent.AgentSession
import com.nova.agent.audio.AudioMode
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.InputChannel
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.tools.ActionScope
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.tools.ToolSchema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Routine steps run through the real ActionExecutor and ActionPolicy. Only the tools and the user
 * are fakes, so these tests show a routine can't skip what a single tool call would have to pass.
 */
class RoutineRunnerTest {
    private var now = 0L
    private val ran = mutableListOf<String>()

    /** A fake tool with a real tool name, so the routine allowlist treats it as that tool. */
    private inner class Fake(
        override val name: String,
        override val tier: ActionTier = ActionTier.SAFE,
        private val pkg: String? = null,
        private val cancelWindow: String? = null,
        private val answerOnly: Boolean = false,
        private val untrusted: Boolean = false,
        private val takesMillis: Long = 0,
        private val hangs: Boolean = false,
        private val longText: Boolean = false,
        private val says: String? = null,
    ) : NovaTool {
        override val definition = ToolSchema.tool(name, "fake")
        override suspend fun plan(input: ToolInput): ToolPlan {
            if (answerOnly) return ToolPlan.Answer(ToolOutcome("Several contacts match; ask the user which one."))
            val request = ActionRequest(name, tier, "do $name", targetPackage = pkg)
            return ToolPlan.Action(request, cancelWindow) {
                now += takesMillis
                if (hangs) awaitCancellation()
                ran += name
                ToolOutcome(if (longText) "x".repeat(5_000) else "$name done", untrusted = untrusted, userSummary = says)
            }
        }
    }

    private inner class FakeUser(
        var context: PolicyContext = PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.EARPHONE, false, 1f),
        private val answers: ArrayDeque<Boolean> = ArrayDeque(),
        private val cancelAt: String? = null,
        private val confirmTakesMillis: Long = 0,
    ) : InteractionHost {
        val asked = mutableListOf<String>()
        override fun policyContext() = context
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String): Boolean {
            asked += prompt
            now += confirmTakesMillis
            return answers.removeFirstOrNull() ?: false
        }
        override suspend fun cancelWindow(announcement: String): Boolean = announcement != cancelAt
    }

    private val tools = listOf(
        Fake("next_alarm", says = "No alarm is set."),
        Fake("play_music"),
        Fake("send_sms", ActionTier.SENSITIVE),
        Fake("call_contact", ActionTier.SENSITIVE),
        Fake("open_app", pkg = "com.phonepe.app"), // a payment app: FORBIDDEN
        Fake("start_navigation", cancelWindow = "Navigating home."),
        Fake("send_whatsapp", answerOnly = true),
        Fake("read_notifications", untrusted = true),
        Fake("set_timer", takesMillis = 2 * 60_000L),
        Fake("set_alarm", hangs = true),
        Fake("media_control", longText = true),
        Fake("ask_user"),
        Fake("run_routine"),
    )
    private val session = AgentSession()
    private val executor = ActionExecutor(ToolRegistry(tools), ActionPolicy(), { false }, EventLog(), ConversationStore())
    private val runner = RoutineRunner(EventLog()) { now }

    private fun routine(vararg tools: String) = Routine("r", "Good morning", tools.map { RoutineStep(it, emptyMap()) })

    private suspend fun run(r: Routine, user: FakeUser): ToolOutcome =
        runner.run(r, ActionScope(user, session) { name, input, host -> executor.run(name, input, host, session) })

    @Test fun `every SENSITIVE step asks on its own, numbered`() = runTest {
        val user = FakeUser(answers = ArrayDeque(listOf(true, true)))
        val out = run(routine("next_alarm", "send_sms", "play_music", "call_contact"), user)
        assertEquals(listOf("Step 2 of 4: Should I do send_sms?", "Step 4 of 4: Should I do call_contact?"), user.asked)
        assertEquals(listOf("next_alarm", "send_sms", "play_music", "call_contact"), ran)
        assertFalse(out.isError)
    }

    @Test fun `run from Settings, the summary says what each step did`() = runTest {
        val out = run(routine("next_alarm", "send_sms", "play_music"), FakeUser(answers = ArrayDeque(listOf(false))))
        assertEquals("\"Good morning\" is done. No alarm is set. Text (SMS): skipped, you said no. Play music: done.", out.userSummary)
    }

    @Test fun `a declined step doesn't run and the routine goes on`() = runTest {
        val user = FakeUser(answers = ArrayDeque(listOf(false)))
        val out = run(routine("send_sms", "play_music"), user)
        assertEquals(listOf("play_music"), ran)
        assertTrue(out.text.contains("1. send_sms: not done (you said no)"))
    }

    @Test fun `a payment step is refused and stops the routine`() = runTest {
        val out = run(routine("play_music", "open_app", "next_alarm"), FakeUser())
        assertEquals(listOf("play_music"), ran)
        assertTrue(out.isError)
        assertTrue(out.text.startsWith("STOPPED"))
        assertTrue(out.userSummary!!.contains(ActionPolicy.PAYMENT_MESSAGE))
    }

    @Test fun `a doubtful voice gets SAFE steps only and the routine stops at the first refusal`() = runTest {
        val user = FakeUser(PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.EARPHONE, false, speakerConfidence = 0.1f))
        val out = run(routine("play_music", "send_sms", "next_alarm"), user)
        assertEquals(listOf("play_music"), ran)
        assertTrue(user.asked.isEmpty())
        assertTrue(out.text.startsWith("STOPPED"))
    }

    @Test fun `Phone mode while locked needs unlock, so the step is skipped, never run`() = runTest {
        val locked = ActionExecutor(ToolRegistry(tools), ActionPolicy(), { true }, EventLog(), ConversationStore())
        val user = FakeUser(PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.PHONE, true, 1f), answers = ArrayDeque(listOf(true)))
        runner.run(routine("send_sms", "next_alarm"), ActionScope(user, session) { n, i, h -> locked.run(n, i, h, session) })
        assertEquals(listOf("next_alarm"), ran)
        assertTrue(user.asked.isEmpty())
    }

    @Test fun `cancelling in a cancel window stops the routine`() = runTest {
        val user = FakeUser(cancelAt = "Navigating home.")
        val out = run(routine("start_navigation", "play_music"), user)
        assertTrue(ran.isEmpty())
        assertEquals(RoutineRunner.CANCELLED_MESSAGE, out.userSummary)
    }

    @Test fun `a step that only answers counts as not done and the routine goes on`() = runTest {
        val out = run(routine("send_whatsapp", "play_music"), FakeUser())
        assertEquals(listOf("play_music"), ran)
        assertTrue(out.text.contains("1. send_whatsapp: not done"))
    }

    @Test fun `nested routines and other tools that aren't allowed are refused at run time`() = runTest {
        for (bad in listOf("run_routine", "ask_user", "made_up")) {
            ran.clear()
            val out = run(routine("play_music", bad, "next_alarm"), FakeUser())
            assertEquals(bad, listOf("play_music"), ran)
            assertTrue(bad, out.text.startsWith("STOPPED"))
        }
    }

    @Test fun `the routine stops after 5 minutes of its own time`() = runTest {
        val out = run(routine("set_timer", "set_timer", "set_timer", "next_alarm"), FakeUser())
        assertEquals(3, ran.size)
        assertEquals("I stopped \"Good morning\" after 3 of 4 steps because it ran past 5 minutes.", out.userSummary)
        assertTrue(out.text.contains(out.userSummary!!))
    }

    @Test fun `waiting for the user doesn't use up the routine's time, but the hard cap still applies`() = runTest {
        val patient = FakeUser(answers = ArrayDeque(listOf(true, true, true)), confirmTakesMillis = 4 * 60_000L)
        run(routine("send_sms", "send_sms", "next_alarm"), patient)
        assertEquals(3, ran.size)

        ran.clear()
        val slow = FakeUser(answers = ArrayDeque(List(5) { true }), confirmTakesMillis = 8 * 60_000L)
        val out = run(routine("send_sms", "send_sms", "send_sms", "next_alarm"), slow)
        assertEquals(2, ran.size)
        assertEquals("I stopped \"Good morning\" after 2 of 4 steps because it took longer than 15 minutes.", out.userSummary)
    }

    @Test fun `untrusted step results mark the routine result and the session`() = runTest {
        val out = run(routine("read_notifications", "play_music"), FakeUser())
        assertTrue(out.untrusted)
        assertTrue(session.untrustedContentSeen)
    }

    @Test fun `the result for Claude is capped`() = runTest {
        val out = run(Routine("r", "Long", List(10) { RoutineStep("media_control", emptyMap()) }), FakeUser())
        assertTrue(out.text.length <= RoutineRunner.MAX_RESULT_CHARS)
    }

    @Test fun `stopping Nova mid-step stops the whole routine`() = runTest {
        val started = CompletableDeferred<Unit>()
        val job = async {
            runner.run(routine("set_alarm", "play_music"), ActionScope(FakeUser(), session) { n, i, h ->
                started.complete(Unit); executor.run(n, i, h, session)
            })
        }
        started.await(); yield()
        job.cancel()
        assertTrue(runCatching { job.await() }.isFailure)
        assertTrue(ran.isEmpty())
    }

    @Test fun `run_routine itself needs the routine's full name in this request`() = runTest {
        val store = listOf(Routine("r", "Good night", listOf(RoutineStep("play_music", emptyMap()))))
        val registry = ToolRegistry(tools.filter { it.name != "run_routine" } + RunRoutineTool({ store }, runner))
        val exec = ActionExecutor(registry, ActionPolicy(), { false }, EventLog(), ConversationStore())
        val user = FakeUser()

        session.beginTurn(); session.addUserWords(listOf("what happened last night"))
        val injected = exec.run("run_routine", mapOf("name" to "night"), user, session)
        assertEquals(OutcomeStatus.DENIED, injected.status)
        assertTrue(ran.isEmpty())

        session.beginTurn(); session.addUserWords(listOf("good night"))
        exec.run("run_routine", mapOf("name" to "good night"), user, session)
        assertEquals(listOf("play_music"), ran)
    }

    @Test fun `run_routine only runs a clear match`() = runTest {
        val store = listOf(
            Routine("a", "Morning walk", listOf(RoutineStep("play_music", emptyMap()))),
            Routine("b", "Morning drive", listOf(RoutineStep("play_music", emptyMap()))),
        )
        val plan = RunRoutineTool({ store }, runner).plan(ToolInput(mapOf("name" to "morning")))
        assertTrue(plan is ToolPlan.Answer)
    }

    @Test fun `a routine's exact name runs it even when a longer name starts the same way`() = runTest {
        val store = listOf(
            Routine("a", "Good night", listOf(RoutineStep("play_music", emptyMap()))),
            Routine("b", "Good night music", listOf(RoutineStep("play_music", emptyMap()))),
        )
        val tool = RunRoutineTool({ store }, runner)
        val short = tool.plan(ToolInput(mapOf("name" to "good night")))
        assertEquals("run the routine \"Good night\"", (short as ToolPlan.Action).request.summary)
        val long = tool.plan(ToolInput(mapOf("name" to "Good night music")))
        assertEquals("run the routine \"Good night music\"", (long as ToolPlan.Action).request.summary)
    }
}
