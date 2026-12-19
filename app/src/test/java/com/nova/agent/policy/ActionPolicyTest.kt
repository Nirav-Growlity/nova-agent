package com.nova.agent.policy

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPolicyTest {

    private val policy = ActionPolicy()

    private fun voice(
        mode: AudioMode = AudioMode.EARPHONE,
        locked: Boolean = false,
        confidence: Float = 1f,
        whisper: Boolean = false,
    ) = PolicyContext(InputChannel.VOICE_WAKE_WORD, mode, locked, confidence, whisper)

    private fun text(channel: InputChannel = InputChannel.CHAT, locked: Boolean = false, mode: AudioMode = AudioMode.PHONE) =
        PolicyContext(channel, mode, locked, 1f)

    private val navigate = ActionRequest("start_navigation", ActionTier.SAFE, "start navigation to Phoenix Mall",
        targetPackage = "com.google.android.apps.maps", targetAppLabel = "Maps")

    private fun openApp(label: String, pkg: String) =
        ActionRequest("open_app", ActionTier.SAFE, "open $label", targetPackage = pkg, targetAppLabel = label)

    private fun tap(vararg texts: String) =
        ActionRequest("tap", ActionTier.SAFE, "tap \"${texts.first()}\"", targetPackage = "com.zeptoconsumerapp", uiTexts = texts.toList())

    // --- SAFE -------------------------------------------------------------------------------

    @Test fun `navigation by voice is allowed in both modes, locked or not`() {
        for (mode in AudioMode.entries) for (locked in listOf(true, false)) {
            assertTrue(policy.evaluate(navigate, voice(mode, locked)) is PolicyDecision.Allow)
        }
    }

    @Test fun `opening an ordinary app is allowed`() {
        assertTrue(policy.evaluate(openApp("Instagram", "com.instagram.android"), voice()) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(openApp("Instagram", "com.instagram.android"), text()) is PolicyDecision.Allow)
    }

    @Test fun `add to cart is a SAFE tap`() {
        assertTrue(policy.evaluate(tap("Add to cart"), voice()) is PolicyDecision.Allow)
    }

    // --- FORBIDDEN --------------------------------------------------------------------------

    @Test fun `payment apps are forbidden on every channel`() {
        val apps = listOf(
            "PhonePe" to "com.phonepe.app",
            "Google Pay" to "com.google.android.apps.nbu.paisa.user",
            "Paytm" to "net.one97.paytm",
            "BHIM" to "in.org.npci.upiapp",
            "HDFC Bank" to "com.snapwork.hdfc",
        )
        for ((label, pkg) in apps) for (ctx in listOf(voice(), text(), voice(AudioMode.PHONE))) {
            val decision = policy.evaluate(openApp(label, pkg), ctx)
            assertTrue("$label should be forbidden", decision is PolicyDecision.Deny && decision.forbidden)
            assertEquals(ActionPolicy.PAYMENT_MESSAGE, (decision as PolicyDecision.Deny).message)
        }
    }

    @Test fun `payment app is forbidden even if only the label gives it away`() {
        val decision = policy.evaluate(openApp("Axis Bank", "com.unknown.thing"), voice())
        assertTrue(decision is PolicyDecision.Deny && decision.forbidden)
    }

    @Test fun `payment buttons are forbidden`() {
        listOf("Pay", "Place order", "Proceed to pay", "Checkout", "Slide to pay", "Buy now", "Pay ₹312").forEach {
            val decision = policy.evaluate(tap(it), voice())
            assertTrue("\"$it\" must be forbidden", decision is PolicyDecision.Deny && decision.forbidden)
        }
    }

    @Test fun `forbidden wins even when declared SAFE and the user is fully trusted`() {
        val decision = policy.evaluate(tap("Proceed to checkout"), text(locked = false))
        assertTrue(decision is PolicyDecision.Deny && decision.forbidden)
    }

    @Test fun `password and OTP fields are forbidden`() {
        val password = ActionRequest("type_text", ActionTier.SAFE, "type into field", isPasswordField = true)
        val otp = ActionRequest("type_text", ActionTier.SAFE, "type into field", fieldHints = listOf("Enter OTP"))
        val upi = ActionRequest("type_text", ActionTier.SAFE, "type into field", fieldHints = listOf("upi_pin_input"))
        val card = ActionRequest("type_text", ActionTier.SAFE, "type into field", fieldHints = listOf("Card number"))
        for (r in listOf(password, otp, upi, card)) {
            val d = policy.evaluate(r, voice())
            assertTrue(d is PolicyDecision.Deny && d.forbidden)
            assertEquals(ActionPolicy.SECRET_FIELD_MESSAGE, (d as PolicyDecision.Deny).message)
        }
    }

    @Test fun `typing a postal PIN code is allowed`() {
        val pin = ActionRequest("type_text", ActionTier.SAFE, "type 560001", fieldHints = listOf("PIN code"))
        assertTrue(policy.evaluate(pin, voice()) is PolicyDecision.Allow)
    }

    @Test fun `declared FORBIDDEN is refused`() {
        val r = ActionRequest("anything", ActionTier.FORBIDDEN, "do a thing")
        assertTrue(policy.evaluate(r, text()).let { it is PolicyDecision.Deny && it.forbidden })
    }

    // --- Text channels and lock state --------------------------------------------------------

    @Test fun `typed commands need an unlocked phone`() {
        for (channel in InputChannel.entries.filter { it.isText }) {
            val d = policy.evaluate(navigate, text(channel, locked = true))
            assertTrue("$channel locked must be denied", d is PolicyDecision.Deny && !d.forbidden)
            assertTrue(policy.evaluate(navigate, text(channel, locked = false)) is PolicyDecision.Allow)
        }
    }

    // --- SENSITIVE ---------------------------------------------------------------------------

    @Test fun `sensitive actions need confirmation naming the action`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti on her mobile")
        val d = policy.evaluate(call, voice(AudioMode.EARPHONE))
        assertTrue(d is PolicyDecision.Confirm)
        d as PolicyDecision.Confirm
        assertEquals("Should I call Shruti on her mobile?", d.prompt)
        assertFalse(d.requireUnlock)
    }

    @Test fun `phone mode sensitive actions also require unlock`() {
        val send = ActionRequest("send_sms", ActionTier.SENSITIVE, "text Mom 'running late'")
        val d = policy.evaluate(send, voice(AudioMode.PHONE))
        assertTrue(d is PolicyDecision.Confirm && d.requireUnlock)
    }

    @Test fun `irreversible UI text escalates SAFE to SENSITIVE`() {
        listOf("Send", "Post", "Delete", "Book", "Submit", "Subscribe", "Uninstall").forEach {
            val d = policy.evaluate(tap(it), voice())
            assertTrue("\"$it\" should need confirmation", d is PolicyDecision.Confirm)
        }
    }

    // --- Speaker confidence and whispers (M2/M3 inputs) --------------------------------------

    @Test fun `low confidence voice is limited to SAFE`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        assertTrue(policy.evaluate(call, voice(confidence = 0.3f)).let { it is PolicyDecision.Deny && !it.forbidden })
        assertTrue(policy.evaluate(navigate, voice(confidence = 0.3f)) is PolicyDecision.Allow)
    }

    @Test fun `unsure whispers are limited to SAFE but confident whispers are not`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        assertTrue(policy.evaluate(call, voice(confidence = 0.7f, whisper = true)) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(call, voice(confidence = 0.9f, whisper = true)) is PolicyDecision.Confirm)
        assertTrue(policy.evaluate(navigate, voice(confidence = 0.2f, whisper = true)) is PolicyDecision.Allow)
    }

    @Test fun `text channels ignore speaker confidence`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        val ctx = PolicyContext(InputChannel.CHAT, AudioMode.EARPHONE, deviceLocked = false, speakerConfidence = 0f)
        assertTrue(policy.evaluate(call, ctx) is PolicyDecision.Confirm)
    }
}
