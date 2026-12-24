package com.nova.agent.routines

import com.nova.agent.agent.AgentSession
import com.nova.agent.audio.AudioMode
import com.nova.agent.context.PhoneNumber
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.InputChannel
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Make a routine called good night: set an alarm for 6:30 and play rain sounds." Claude proposes,
 * the phone checks it with the same RoutineRules as the Settings editor, reads the whole list back,
 * and saves only after a yes. Run through the real ActionExecutor and ActionPolicy.
 */
class CreateRoutineToolTest {
    private val saved = mutableListOf<Routine>()
    private var existing = emptyList<Routine>()
    private var contacts = listOf("Priya Sharma")
    private val env get() = RoutineEnv(
        apps = emptyList(),
        contactNames = contacts,
        phones = contacts.associateWith { listOf(PhoneNumber("98450 12345", "mobile", true)) },
        savingAt = ZonedDateTime.of(2026, 12, 21, 21, 0, 0, 0, ZoneId.of("Asia/Kolkata")),
    )
    private val tool = CreateRoutineTool(
        check = { RoutineRules.validate(it, existing, env) },
        save = { saved += it; emptyList() },
    )
    private val session = AgentSession()
    private val executor = ActionExecutor(ToolRegistry(listOf(tool)), ActionPolicy(), { false }, EventLog(), ConversationStore())

    private class User(private val yes: Boolean) : InteractionHost {
        val asked = mutableListOf<String>()
        override fun policyContext() = PolicyContext(InputChannel.CHAT, AudioMode.EARPHONE, false, 1f)
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String): Boolean { asked += prompt; return yes }
        override suspend fun cancelWindow(announcement: String) = true
    }

    private fun step(tool: String, vararg args: Pair<String, String>) =
        mapOf("tool" to tool, "args" to args.map { mapOf("key" to it.first, "value" to it.second) })

    private val goodNight = mapOf(
        "name" to "good night",
        "steps" to listOf(
            step("set_alarm", "hour" to "6", "minute" to "30"),
            step("play_music", "query" to "rain sounds"),
        ),
    )

    private suspend fun run(input: Map<String, Any>, user: User, words: String = "make a routine called good night: set an alarm for 6:30 and play rain sounds") =
        run { session.beginTurn(); session.addUserWords(listOf(words)); executor.run("create_routine", input, user, session) }

    @Test fun `it is SENSITIVE, saves memory and needs the name in this request's words`() = runTest {
        val plan = tool.plan(ToolInput(goodNight)) as ToolPlan.Action
        assertEquals(ActionTier.SENSITIVE, plan.request.declaredTier)
        assertTrue(plan.request.savesMemory)
        assertEquals("good night", plan.request.requiredUserWords)
        assertTrue(plan.request.wordsThisTurn)
    }

    @Test fun `the confirmation reads back every step`() = runTest {
        val user = User(yes = false)
        run(goodNight, user)
        assertEquals(listOf("Should I save a routine called \"good night\": 1. Set an alarm: 06:30. 2. Play music: rain sounds?"), user.asked)
    }

    @Test fun `optional settings that aren't the default are read back too`() = runTest {
        val input = mapOf("name" to "home time", "steps" to listOf(
            step("send_sms", "contact" to "Priya Sharma", "message" to "on my way", "which_number" to "mobile"),
            step("play_music", "query" to "lofi", "app" to "spotify"),
        ))
        val plan = tool.plan(ToolInput(input)) as ToolPlan.Action
        assertEquals(
            "save a routine called \"home time\": 1. Text (SMS): Priya Sharma, on my way (which number: mobile). 2. Play music: lofi (music app: Spotify)",
            plan.request.summary,
        )
    }

    @Test fun `WhatsApp's default mobile number is said, not left out`() {
        val step = RoutineStep("send_whatsapp", mapOf("contact" to "Priya Sharma", "message" to "hi"))
        assertEquals("WhatsApp message: Priya Sharma, hi (which number: mobile)", RoutineSteps.readBack(step))
    }

    @Test fun `nothing is saved until the user says yes`() = runTest {
        val no = run(goodNight, User(yes = false))
        assertEquals(OutcomeStatus.DECLINED, no.status)
        assertTrue(saved.isEmpty())
        val yes = run(goodNight, User(yes = true))
        assertEquals(OutcomeStatus.DONE, yes.status)
        assertEquals(1, saved.size)
        assertEquals("good night", saved[0].name)
        assertEquals(listOf("set_alarm", "play_music"), saved[0].steps.map { it.tool })
        assertNull(saved[0].trigger) // triggers are set in Settings only
    }

    @Test fun `refused right after Nova read notifications or another app's screen`() = runTest {
        session.markUntrusted()
        val user = User(yes = true)
        val out = run(goodNight, user)
        assertEquals(OutcomeStatus.DENIED, out.status)
        assertTrue(user.asked.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test fun `the name must be the user's own words`() = runTest {
        val out = run(goodNight, User(yes = true), words = "set an alarm for 6:30 and play rain sounds every night")
        assertEquals(OutcomeStatus.DENIED, out.status)
        assertTrue(saved.isEmpty())
    }

    @Test fun `the same RoutineRules as Settings refuse it before anything is asked`() = runTest {
        val secret = mapOf("name" to "bank", "steps" to listOf(step("send_sms", "contact" to "Priya Sharma", "message" to "my PIN is 4821")))
        val plan = tool.plan(ToolInput(secret))
        assertTrue(plan is ToolPlan.Answer)
        assertTrue((plan as ToolPlan.Answer).outcome.text.startsWith("Not saved"))
        val unknownContact = mapOf("name" to "bank", "steps" to listOf(step("call_contact", "contact" to "Rahul")))
        assertTrue(tool.plan(ToolInput(unknownContact)) is ToolPlan.Answer)
    }

    @Test fun `a step outside the allowlist or a command-word name is refused`() = runTest {
        assertTrue(tool.plan(ToolInput(mapOf("name" to "notes", "steps" to listOf(step("remember", "name" to "x"))))) is ToolPlan.Answer)
        assertTrue(tool.plan(ToolInput(mapOf("name" to "play music", "steps" to listOf(step("next_alarm"))))) is ToolPlan.Answer)
        assertTrue(tool.plan(ToolInput(mapOf("name" to "empty", "steps" to emptyList<Any>()))) is ToolPlan.Answer)
    }

    @Test fun `if the check gives a different answer after the yes, nothing is saved`() = runTest {
        val plan = tool.plan(ToolInput(mapOf("name" to "call her", "steps" to listOf(step("call_contact", "contact" to "Priya Sharma"))))) as ToolPlan.Action
        contacts = listOf("Priya Sharma", "Priya Sharma") // a namesake appeared while the user was answering
        val out = plan.execute(com.nova.agent.tools.ActionScope(User(true), session))
        assertTrue(out.isError)
        assertTrue(saved.isEmpty())
    }
}
