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

    // --- M4: personal content, unchecked commands, learning ---------------------------------

    private val readNotifications =
        ActionRequest("read_notifications", ActionTier.SAFE, "read your notifications", readsPersonalContent = true)

    @Test fun `reading notifications aloud on the phone speaker needs confirmation and unlock`() {
        val decision = policy.evaluate(readNotifications, voice(AudioMode.PHONE))
        assertTrue(decision is PolicyDecision.Confirm)
        decision as PolicyDecision.Confirm
        assertTrue(decision.requireUnlock)
        assertEquals("Should I read your notifications?", decision.prompt)
    }

    @Test fun `reading notifications in earphones or as text is allowed`() {
        assertTrue(policy.evaluate(readNotifications, voice(AudioMode.EARPHONE)) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(readNotifications, text(mode = AudioMode.PHONE)) is PolicyDecision.Allow)
    }

    @Test fun `a doubtful voice can't have notifications read out on the speaker`() {
        val decision = policy.evaluate(readNotifications, voice(AudioMode.PHONE, confidence = 0.2f))
        assertTrue(decision is PolicyDecision.Deny)
    }

    @Test fun `a doubtful voice can't have notifications read even in earphones`() {
        // e.g. push-to-talk on a locked phone, which starts unverified
        assertTrue(policy.evaluate(readNotifications, voice(AudioMode.EARPHONE, locked = true, confidence = 0f)) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(readNotifications, voice(AudioMode.EARPHONE, whisper = true, confidence = 0.6f)) is PolicyDecision.Deny)
    }

    @Test fun `an unchecked voice command needs unlock for calls even with earphones`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        val decision = policy.evaluate(call, voice(AudioMode.EARPHONE).copy(commandUnverified = true))
        assertTrue(decision is PolicyDecision.Confirm)
        decision as PolicyDecision.Confirm
        assertTrue(decision.requireUnlock)
        assertEquals(PolicyDecision.Confirm.HANDS_FREE_HINT, decision.unlockHint)
    }

    @Test fun `a checked voice command in earphones confirms without unlock`() {
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        val decision = policy.evaluate(call, voice(AudioMode.EARPHONE)) as PolicyDecision.Confirm
        assertFalse(decision.requireUnlock)
    }

    @Test fun `unchecked commands don't affect SAFE actions or typed commands`() {
        assertTrue(policy.evaluate(navigate, voice().copy(commandUnverified = true)) is PolicyDecision.Allow)
        val call = ActionRequest("call_contact", ActionTier.SENSITIVE, "call Shruti")
        val typed = text(mode = AudioMode.EARPHONE).copy(commandUnverified = true)
        assertFalse((policy.evaluate(call, typed) as PolicyDecision.Confirm).requireUnlock)
    }

    private fun learn(heard: String) =
        ActionRequest("remember_correction", ActionTier.SAFE, "remember that \"$heard\" means Shruti Rao", learnsFrom = heard)

    @Test fun `a correction from the user's own words is learned`() {
        val ctx = voice().copy(userWords = listOf("call shooty", "call shoot e"))
        assertTrue(policy.evaluate(learn("shooty"), ctx) is PolicyDecision.Allow)
    }

    @Test fun `a correction the user never said is refused`() {
        val ctx = voice().copy(userWords = listOf("call mom"))
        val decision = policy.evaluate(learn("shooty"), ctx)
        assertTrue(decision is PolicyDecision.Deny)
        assertEquals("I can only learn a name you said yourself.", (decision as PolicyDecision.Deny).message)
    }

    @Test fun `a correction must be whole words the user said, ignoring spacing`() {
        val ctx = voice().copy(userWords = listOf("call shoo tea now"))
        assertTrue(policy.evaluate(learn("shootea"), ctx) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(learn("shoo tea"), ctx) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(learn("shooty"), ctx) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(learn("hoo"), ctx) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(learn("teanow"), ctx) is PolicyDecision.Allow)
    }

    @Test fun `a doubtful voice can't teach names`() {
        val ctx = voice(confidence = 0.1f).copy(userWords = listOf("call shooty"))
        assertTrue(policy.evaluate(learn("shooty"), ctx) is PolicyDecision.Deny)
    }

    @Test fun `short fragments are never learned`() {
        val ctx = voice().copy(userWords = listOf("call a to b"))
        assertTrue(policy.evaluate(learn("a"), ctx) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(learn("to"), ctx) is PolicyDecision.Deny)
    }

    @Test fun `nothing is learned after notifications entered the conversation`() {
        val ctx = voice().copy(userWords = listOf("call shooty"), untrustedContentSeen = true)
        assertTrue(policy.evaluate(learn("shooty"), ctx) is PolicyDecision.Deny)
    }

    @Test fun `saying a payment app name out loud does not unlock it`() {
        val pay = ActionRequest("open_app", ActionTier.SAFE, "open PhonePe", targetPackage = "com.phonepe.app")
        val decision = policy.evaluate(pay, voice().copy(userWords = listOf("open phonepe")))
        assertTrue(decision is PolicyDecision.Deny && decision.forbidden)
    }
}
