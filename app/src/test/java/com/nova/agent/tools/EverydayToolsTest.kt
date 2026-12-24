package com.nova.agent.tools

import com.nova.agent.agent.AgentSession
import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.PolicyContext
import com.nova.agent.policy.PolicyDecision
import com.nova.agent.reminders.Reminder
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reminder tools, volume steps, and what the policy makes of them. */
class EverydayToolsTest {
    private class FakeDesk : ReminderDesk {
        val list = mutableListOf<Reminder>()
        var room = true
        var armed = 0
        override var visible = true
        override var exact = true
        override suspend fun all() = list.toList()
        override suspend fun add(reminder: Reminder) = room.also { if (it) list += reminder }
        override suspend fun remove(id: String) { list.removeAll { it.id == id } }
        override suspend fun arm(): Boolean { armed++; return true }
        override fun now(): LocalDateTime = LocalDateTime.of(2026, 12, 22, 12, 0)
    }

    private class FakeHost(private val context: PolicyContext) : InteractionHost {
        override fun policyContext() = context
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String) = false
        override suspend fun cancelWindow(announcement: String) = true
    }

    private val desk = FakeDesk()
    private val scope = ActionScope(FakeHost(voice()), AgentSession())
    private val policy = ActionPolicy()

    private fun voice(untrusted: Boolean = false, confidence: Float = 1f, mode: AudioMode = AudioMode.PHONE, locked: Boolean = true) =
        PolicyContext(InputChannel.VOICE_WAKE_WORD, mode, locked, confidence, untrustedContentSeen = untrusted)

    private fun input(text: String = "call Mom", date: String = "2026-12-22", hour: Int = 18, minute: Int = 0) =
        ToolInput(mapOf("text" to text, "date" to date, "hour" to hour, "minute" to minute))

    private suspend fun plan(tool: NovaTool, input: ToolInput) = tool.plan(input) as ToolPlan.Action

    // --- set -------------------------------------------------------------------------------

    @Test fun `a reminder is saved and armed, and said back with its time`() = runTest {
        val p = plan(SetReminderTool(desk), input())
        assertEquals("remind you today at 6:00 PM: call Mom", p.request.summary)
        assertTrue(desk.list.isEmpty()) // nothing before the policy has decided
        val out = p.execute(scope)
        assertFalse(out.isError)
        assertEquals("Reminder set for today at 6:00 PM.", out.userSummary)
        assertEquals(LocalDateTime.of(2026, 12, 22, 18, 0), desk.list.single().at)
        assertEquals(1, desk.armed)
    }

    @Test fun `a past, impossible or empty reminder is sent back to Claude`() = runTest {
        val tool = SetReminderTool(desk)
        for (bad in listOf(input(hour = 11), input(hour = 12), input(date = "tomorrow"), input(date = "2026-02-30"), input(hour = 24), input(minute = 60), input(text = " "), input(date = "2036-01-01"))) {
            val answer = tool.plan(bad)
            assertTrue("$bad", answer is ToolPlan.Answer && answer.outcome.isError)
        }
    }

    @Test fun `the user hears when a reminder may be late, unseen or not saved`() = runTest {
        desk.exact = false
        assertTrue(plan(SetReminderTool(desk), input()).execute(scope).text.contains("an hour late"))
        desk.visible = false
        assertTrue(plan(SetReminderTool(desk), input()).execute(scope).text.contains("notifications are off"))
        desk.room = false
        assertTrue(plan(SetReminderTool(desk), input()).execute(scope).isError)
    }

    // --- cancel ----------------------------------------------------------------------------

    @Test fun `one match is cancelled, several are asked about`() = runTest {
        val at = LocalDateTime.of(2026, 12, 22, 21, 0)
        desk.list += listOf(Reminder("a", "take medicine", at), Reminder("b", "take medicine", at.plusHours(10)), Reminder("c", "buy milk", at))
        val tool = CancelReminderTool(desk)
        val several = plan(tool, ToolInput(mapOf("words" to "medicine"))).execute(scope)
        assertEquals(OutcomeStatus.NOT_RUN, several.status)
        assertEquals(3, desk.list.size)
        assertTrue(plan(tool, ToolInput(mapOf("words" to "milk"))).execute(scope).text.startsWith("Cancelled"))
        assertEquals(listOf("a", "b"), desk.list.map { it.id })
        assertEquals(OutcomeStatus.NOT_RUN, plan(tool, ToolInput(mapOf("words" to "dentist"))).execute(scope).status)
    }

    @Test fun `finding a reminder never answers before the policy check`() = runTest {
        desk.list += Reminder("a", "biopsy results", LocalDateTime.of(2026, 12, 22, 21, 0))
        val p = plan(CancelReminderTool(desk), ToolInput(mapOf("words" to "results")))
        assertFalse(p.request.summary.contains("biopsy"))
        assertTrue(policy.evaluate(p.request, voice(confidence = 0.4f)) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(plan(ListRemindersTool(desk), ToolInput(emptyMap<String, Any>())).request, voice(confidence = 0.4f)) is PolicyDecision.Deny)
    }

    // --- policy ----------------------------------------------------------------------------

    @Test fun `after web or message text a reminder is asked about, without needing an unlock`() = runTest {
        val r = plan(SetReminderTool(desk), input()).request
        assertTrue(policy.evaluate(r, voice()) is PolicyDecision.Allow)
        val d = policy.evaluate(r, voice(untrusted = true)) as PolicyDecision.Confirm
        assertEquals("Should I remind you today at 6:00 PM: call Mom?", d.prompt)
        assertFalse(d.requireUnlock)
    }

    @Test fun `other simple actions are still not asked about`() {
        assertTrue(policy.evaluate(ActionRequest("torch", com.nova.agent.policy.ActionTier.SAFE, "turn the torch on"), voice(untrusted = true)) is PolicyDecision.Allow)
    }

    // --- volume ----------------------------------------------------------------------------

    @Test fun `percentages land on the phone's steps`() {
        fun set(p: Int, max: Int = 16, min: Int = 0) = VolumeSteps.target(VolumeSteps.SET, p, 5, min, max)
        assertEquals(8, set(50))
        assertEquals(16, set(100))
        assertEquals(0, set(0))
        assertEquals(1, set(1)) // not silence
        assertEquals(1, set(0, min = 1)) // a stream that can't be silent
        assertEquals(80, set(50, max = 160))
        assertEquals(50, VolumeSteps.percent(8, 16))
    }

    @Test fun `louder and quieter always move, and stop at the ends`() {
        fun nudge(action: String, from: Int, max: Int = 16) = VolumeSteps.target(action, 0, from, 0, max)
        assertEquals(7, nudge(VolumeSteps.UP, 5))
        assertEquals(3, nudge(VolumeSteps.DOWN, 5))
        assertEquals(16, nudge(VolumeSteps.UP, 15))
        assertEquals(0, nudge(VolumeSteps.DOWN, 1))
        assertEquals(3, nudge(VolumeSteps.UP, 2, max = 5))
    }

    @Test fun `a volume Android holds back is noticed`() {
        assertEquals(true, VolumeSteps.heldBack(VolumeSteps.UP, 104, now = 80)) // seen on the phone with earbuds
        assertEquals(true, VolumeSteps.heldBack(VolumeSteps.SET, 160, now = 80))
        assertEquals(false, VolumeSteps.heldBack(VolumeSteps.UP, 104, now = 104))
        assertEquals(false, VolumeSteps.heldBack(VolumeSteps.DOWN, 56, now = 40))
        assertEquals(false, VolumeSteps.heldBack(VolumeSteps.MUTE, null, now = 0))
    }
}
