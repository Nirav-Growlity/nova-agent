package com.nova.agent.policy

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A routine trigger is not the user (M7). When a routine's simple steps run on the trigger alone
 * (`unattended`), the policy allows only plain SAFE actions, on an unlocked phone, outside quiet
 * hours, and never turns one into a question: there is nobody to answer it.
 */
class TriggerPolicyTest {
    private val policy = ActionPolicy()
    private val unattended = PolicyContext(InputChannel.CHAT, AudioMode.EARPHONE, deviceLocked = false, speakerConfidence = 0f, unattended = true)

    private fun safe(summary: String = "say the next alarm") = ActionRequest("next_alarm", ActionTier.SAFE, summary)

    private fun denied(request: ActionRequest, context: PolicyContext = unattended): PolicyDecision.Deny {
        val d = policy.evaluate(request, context)
        assertTrue("expected Deny, got $d", d is PolicyDecision.Deny)
        return d as PolicyDecision.Deny
    }

    @Test fun `a plain SAFE step may run on the trigger alone`() {
        assertTrue(policy.evaluate(safe(), unattended) is PolicyDecision.Allow)
    }

    @Test fun `a SENSITIVE step is refused, never asked`() {
        for (tool in listOf("send_sms", "call_contact", "send_whatsapp", "remember", "create_routine")) {
            val d = denied(ActionRequest(tool, ActionTier.SENSITIVE, "do $tool"))
            assertEquals(ActionPolicy.UNATTENDED_MESSAGE, d.message)
        }
    }

    @Test fun `a SAFE step that a screen word makes SENSITIVE is refused`() {
        denied(ActionRequest("tap", ActionTier.SAFE, "tap Send", uiTexts = listOf("Send"), drivesScreen = true))
        denied(ActionRequest("tap", ActionTier.SAFE, "tap Follow", uiTexts = listOf("Follow")))
    }

    @Test fun `reading personal content, driving a screen, memory, learning and own-words steps are refused`() {
        denied(ActionRequest("read_notifications", ActionTier.SAFE, "read notifications", readsPersonalContent = true))
        denied(ActionRequest("use_app", ActionTier.SAFE, "use Google", readsPersonalContent = true))
        denied(ActionRequest("scroll", ActionTier.SAFE, "scroll", drivesScreen = true))
        denied(ActionRequest("remember", ActionTier.SAFE, "remember", savesMemory = true))
        denied(ActionRequest("remember_correction", ActionTier.SAFE, "learn", learnsFrom = "shooty"))
        denied(ActionRequest("run_routine", ActionTier.SAFE, "run x", requiredUserWords = "good night", wordsThisTurn = true))
    }

    @Test fun `the opt-in is refused while the phone is locked`() {
        denied(safe(), unattended.copy(deviceLocked = true))
    }

    @Test fun `the opt-in is refused in quiet hours`() {
        val d = denied(safe(), unattended.copy(quietHours = true))
        assertTrue(d.reason, d.reason.contains("quiet"))
    }

    @Test fun `payments stay forbidden, whatever the trigger`() {
        val d = denied(ActionRequest("open_app", ActionTier.SAFE, "open PhonePe", targetPackage = "com.phonepe.app"))
        assertTrue(d.forbidden)
        assertTrue(denied(ActionRequest("type_text", ActionTier.SAFE, "type", fieldHints = listOf("Enter OTP"))).forbidden)
    }

    @Test fun `quiet hours alone don't change what the user can do themselves`() {
        val user = PolicyContext(InputChannel.CHAT, AudioMode.EARPHONE, deviceLocked = false, speakerConfidence = 1f, quietHours = true)
        assertTrue(policy.evaluate(safe(), user) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(ActionRequest("send_sms", ActionTier.SENSITIVE, "text Shruti"), user) is PolicyDecision.Confirm)
    }
}
