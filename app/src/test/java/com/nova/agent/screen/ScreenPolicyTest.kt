package com.nova.agent.screen

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.policy.PolicyDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screen actions (M5) through the real ActionPolicy: the existing rules must hold for taps and typing. */
class ScreenPolicyTest {

    private val policy = ActionPolicy()
    private val typed = PolicyContext(InputChannel.CHAT, AudioMode.PHONE, deviceLocked = false, speakerConfidence = 1f)
    private val ownerVoice = PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.EARPHONE, false, 0.9f)
    private val doubtfulVoice = PolicyContext(InputChannel.VOICE_WAKE_WORD, AudioMode.EARPHONE, false, 0.2f)

    private fun flat(node: ScreenNode, label: String = node.ownLabel.orEmpty(), neighbours: List<String> = emptyList(), ref: Int = 1) =
        FlatNode(ref, node, "button", label, node.takeIf { it.clickable }, neighbours)

    private fun button(text: String? = null, desc: String? = null, id: String? = null, pkg: String = "com.zeptoconsumerapp") =
        ScreenNode(className = "android.widget.Button", text = text, contentDesc = desc, viewId = id, clickable = true,
            packageName = pkg, bounds = Bounds(0, 0, 100, 100))

    private fun field(hint: String? = null, id: String? = null, password: Boolean = false, labeledBy: String? = null, pkg: String = "com.app") =
        ScreenNode(className = "android.widget.EditText", hint = hint, viewId = id, editable = true, clickable = true,
            password = password, labeledBy = labeledBy, packageName = pkg, bounds = Bounds(0, 0, 100, 100))

    private fun tap(node: ScreenNode, neighbours: List<String> = emptyList(), app: String = "Zepto") =
        ScreenRequests.tap(flat(node, neighbours = neighbours), node.packageName, app)

    private fun ActionRequest.decide(ctx: PolicyContext = typed) = policy.evaluate(this, ctx)

    private fun PolicyDecision.isForbidden() = this is PolicyDecision.Deny && forbidden

    // --- taps ---------------------------------------------------------------------------------

    @Test fun `an ordinary tap is allowed`() {
        assertTrue(tap(button("Add to cart")).decide() is PolicyDecision.Allow)
        assertTrue(tap(button(desc = "Search")).decide(ownerVoice) is PolicyDecision.Allow)
    }

    @Test fun `payment buttons are refused by text, description or view id`() {
        assertTrue(tap(button("Pay now")).decide().isForbidden())
        assertTrue(tap(button("Place order")).decide().isForbidden())
        assertTrue(tap(button(desc = "Proceed to checkout")).decide().isForbidden())
        assertTrue(tap(button(id = "com.app:id/btn_placeOrder")).decide().isForbidden())
        assertTrue(tap(button("Slide to pay")).decide().isForbidden())
    }

    @Test fun `a harmless-looking button next to a payment label is refused`() {
        val d = tap(button("Proceed"), neighbours = listOf("Pay ₹499")).decide()
        assertTrue(d.isForbidden())
    }

    @Test fun `the row a text sits in counts too`() {
        val row = ScreenNode(className = "android.view.ViewGroup", contentDesc = "Buy now", clickable = true, packageName = "com.flipkart.android", bounds = Bounds(0, 0, 10, 10))
        val label = ScreenNode(className = "android.widget.TextView", text = "₹1,299", packageName = "com.flipkart.android", bounds = Bounds(0, 0, 10, 10))
        val request = ScreenRequests.tap(FlatNode(1, label, "text", "₹1,299", row, emptyList()), "com.flipkart.android", "Flipkart")
        assertTrue("Buy now" in request.uiTexts)
        assertTrue(request.decide().isForbidden())
    }

    @Test fun `irreversible taps need a yes, with a question written from the screen`() {
        val d = tap(button("Send"), app = "WhatsApp").decide()
        assertTrue(d is PolicyDecision.Confirm)
        assertEquals("Should I tap \"Send\" in WhatsApp?", (d as PolicyDecision.Confirm).prompt)
        assertTrue(tap(button(desc = "Delete chat")).decide() is PolicyDecision.Confirm)
        assertTrue(tap(button("Follow")).decide() is PolicyDecision.Confirm)
    }

    @Test fun `any tap inside a payment or banking app is refused`() {
        assertTrue(tap(button("Home", pkg = "com.phonepe.app")).decide().isForbidden())
        assertTrue(tap(button("Statement", pkg = "com.snapwork.hdfc")).decide().isForbidden())
    }

    @Test fun `permission, installer, Play and Nova's own screens are refused`() {
        for (pkg in listOf(
            "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.android.systemui",
            "com.android.vending", "com.google.android.gms", "com.nova.agent",
        )) {
            val d = tap(button("Allow", pkg = pkg)).decide()
            assertTrue(pkg, d is PolicyDecision.Deny && d.forbidden && d.message == ActionPolicy.SYSTEM_SCREEN_MESSAGE)
        }
    }

    @Test fun `changing system settings needs a yes, opening Settings does not`() {
        val toggle = ScreenNode(className = "android.widget.Switch", text = "Dark theme", checkable = true, packageName = "com.android.settings", bounds = Bounds(0, 0, 9, 9))
        val d = ScreenRequests.tap(flat(toggle), "com.android.settings", "Settings").decide()
        assertTrue(d is PolicyDecision.Confirm)
        assertEquals("SENSITIVE (changing system settings)", d.reason)
        val searchSwitch = toggle.copy(packageName = "com.google.android.settings.intelligence")
        assertTrue(ScreenRequests.tap(flat(searchSwitch), searchSwitch.packageName, "Settings").decide() is PolicyDecision.Confirm)
        val open = ActionRequest("open_app", ActionTier.SAFE, "open Settings", targetPackage = "com.android.settings", targetAppLabel = "Settings")
        assertTrue(open.decide() is PolicyDecision.Allow)
    }

    @Test fun `a doubtful voice can't make sensitive taps`() {
        val d = tap(button("Send")).decide(doubtfulVoice)
        assertTrue(d is PolicyDecision.Deny && !d.forbidden)
    }

    // --- coordinate taps (vision fallback) ------------------------------------------------------

    @Test fun `a coordinate tap always needs a yes`() {
        val d = ScreenRequests.tapPoint(300, 900, "Start button", emptyList(), "com.game", "Game").decide()
        assertTrue(d is PolicyDecision.Confirm)
        assertTrue((d as PolicyDecision.Confirm).prompt.contains("(300, 900)"))
        assertTrue(ScreenRequests.tapPoint(1, 1, "Start", emptyList(), "com.game", "Game").decide(doubtfulVoice) is PolicyDecision.Deny)
    }

    @Test fun `a coordinate tap's question names what the screen shows, not Claude's label`() {
        val covering = listOf(flat(button("Next level")))
        val d = ScreenRequests.tapPoint(10, 20, "Claim free reward", covering, "com.game", "Game").decide() as PolicyDecision.Confirm
        assertEquals("Should I tap the screen at (10, 20) in Game on \"Next level\"?", d.prompt)
        val bare = ScreenRequests.tapPoint(10, 20, "Claim free reward", emptyList(), "com.game", "Game").decide() as PolicyDecision.Confirm
        assertFalse(bare.prompt.contains("Claim"))
    }

    @Test fun `a coordinate tap on a payment button is refused, whatever it is called`() {
        assertTrue(ScreenRequests.tapPoint(1, 1, "Pay now", emptyList(), "com.game", "Game").decide().isForbidden())
        val covering = listOf(flat(button("Checkout")))
        assertTrue(ScreenRequests.tapPoint(1, 1, "Next", covering, "com.shop", "Shop").decide().isForbidden())
    }

    // --- typing -------------------------------------------------------------------------------

    @Test fun `typing in an ordinary field is allowed`() {
        val f = flat(field(hint = "Search for products", id = "com.app:id/search_src_text"))
        assertTrue(ScreenRequests.type(f, "paneer", submit = true, "com.app", "Zepto").decide() is PolicyDecision.Allow)
    }

    @Test fun `password fields are refused, by flag or by hint`() {
        assertTrue(ScreenRequests.type(flat(field(hint = "Enter here", password = true)), "x", false, "com.app", "App").decide().isForbidden())
        assertTrue(ScreenRequests.type(flat(field(hint = "Password")), "x", false, "com.app", "App").decide().isForbidden())
    }

    @Test fun `OTP, PIN, CVV, card and UPI fields are refused by hint, id, label or neighbour`() {
        val cases = listOf(
            field(hint = "Enter OTP"),
            field(id = "com.app:id/et_upi_pin"),
            field(id = "com.app:id/cvv"),
            field(labeledBy = "Card number"),
            field(hint = "Verification code"),
        )
        for (c in cases) assertTrue(c.toString(), ScreenRequests.type(flat(c), "1234", false, "com.app", "App").decide().isForbidden())
        val neighbour = FlatNode(1, field(), "field", "", null, listOf("Enter the 6-digit OTP"))
        assertTrue(ScreenRequests.type(neighbour, "1234", false, "com.app", "App").decide().isForbidden())
    }

    @Test fun `a PIN code (postal) field is still allowed`() {
        assertTrue(ScreenRequests.type(flat(field(hint = "PIN code")), "560066", false, "com.app", "App").decide() is PolicyDecision.Allow)
    }

    @Test fun `pressing Enter in a message box needs a yes, in a search box it doesn't`() {
        val message = flat(field(hint = "Message", id = "com.whatsapp:id/entry"))
        val d = ScreenRequests.type(message, "On my way", submit = true, "com.whatsapp", "WhatsApp").decide()
        assertTrue(d is PolicyDecision.Confirm)
        assertEquals("Should I type \"On my way\" into the \"Message\" field in WhatsApp and send it?", (d as PolicyDecision.Confirm).prompt)
        assertTrue(ScreenRequests.type(message, "On my way", submit = false, "com.whatsapp", "WhatsApp").decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.isSearchField(flat(field(id = "com.android.chrome:id/url_bar"))))
        assertFalse(ScreenRequests.isSearchField(message))
    }

    @Test fun `field hints come from hint, id, description and label`() {
        val f = FlatNode(1, field(hint = "Name", id = "com.app:id/full_name", labeledBy = "Your name").copy(contentDesc = "Name field"), "field", "", null, listOf("Shipping"))
        assertEquals(listOf("Name", "full_name", "Name field", "Your name", "Shipping"), ScreenRequests.fieldHints(f))
    }

    // --- scrolling, back, reading ---------------------------------------------------------------

    @Test fun `scrolling is safe but not in a payment app`() {
        assertTrue(ScreenRequests.navigate("scroll down", "com.app", "App").decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.navigate("scroll down", "net.one97.paytm", "Paytm").decide().isForbidden())
    }

    @Test fun `Back can't answer a permission dialog, and needs a yes in Settings`() {
        val onDialog = ScreenRequests.navigate("go back", "com.google.android.permissioncontroller", null, answersDialogs = true)
        assertTrue(onDialog.decide().isForbidden())
        assertTrue(ScreenRequests.navigate("go back", "com.android.settings", "Settings", answersDialogs = true).decide() is PolicyDecision.Confirm)
        assertTrue(ScreenRequests.navigate("go back", "com.whatsapp", "WhatsApp", answersDialogs = true).decide() is PolicyDecision.Allow)
    }

    @Test fun `payment, banking and system screens are never read`() {
        assertNotNull(ScreenRequests.readRefusal("com.phonepe.app", "PhonePe"))
        assertNotNull(ScreenRequests.readRefusal("com.example.unknown", "Kotak Bank"))
        assertNotNull(ScreenRequests.readRefusal("com.google.android.permissioncontroller", null))
        assertNull(ScreenRequests.readRefusal("com.android.settings", "Settings"))
        assertNull(ScreenRequests.readRefusal("com.whatsapp", "WhatsApp"))
    }
}
