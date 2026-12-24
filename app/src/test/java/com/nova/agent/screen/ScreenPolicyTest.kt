package com.nova.agent.screen

import android.view.inputmethod.EditorInfo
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

    private fun tap(node: ScreenNode, neighbours: List<String> = emptyList(), app: String = "Zepto", window: List<FlatNode> = emptyList()) =
        ScreenRequests.tap(flat(node, neighbours = neighbours), node.packageName, app, window)

    private fun words(text: String, id: String? = null) = flat(ScreenNode(className = "android.widget.TextView", text = text, viewId = id, bounds = Bounds(0, 0, 9, 9)))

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
        assertEquals("Should I go ahead with \"Send\" in WhatsApp?", (d as PolicyDecision.Confirm).prompt)
        assertTrue(tap(button(desc = "Delete chat")).decide() is PolicyDecision.Confirm)
        assertTrue(tap(button("Follow")).decide() is PolicyDecision.Confirm)
    }

    @Test fun `sending asks about the message and the person, not about a button`() {
        val chat = listOf(
            words("Rahul", id = "com.whatsapp:id/conversation_contact_name"),
            flat(field(hint = "Message", id = "com.whatsapp:id/entry", pkg = "com.whatsapp").copy(text = "On my way")),
        )
        val d = tap(button(desc = "Send", pkg = "com.whatsapp"), app = "WhatsApp", window = chat).decide() as PolicyDecision.Confirm
        assertEquals("Should I send \"On my way\" to Rahul in WhatsApp?", d.prompt)
    }

    @Test fun `shopping taps don't ask, whatever is written around them`() {
        val around = listOf("Share", "Book of Tea", "Remove", "Follow us")
        assertTrue(tap(button("ADD"), neighbours = around).decide() is PolicyDecision.Allow)
        assertTrue(tap(button("Remove")).decide() is PolicyDecision.Allow)
        assertTrue(tap(button("Confirm location")).decide() is PolicyDecision.Allow)
        assertTrue(tap(button("ADD", id = "com.zeptoconsumerapp:id/share_and_add")).decide() is PolicyDecision.Allow)
        val card = ScreenNode(className = "android.view.ViewGroup", clickable = true, packageName = "com.zeptoconsumerapp", bounds = Bounds(0, 0, 9, 9))
        val book = FlatNode(1, card, "item", "The Little Book of Hygge \u00b7 a gift to share with friends \u00b7 \u20b9399", card, emptyList())
        assertTrue(ScreenRequests.tap(book, card.packageName, "Zepto").decide() is PolicyDecision.Allow)
    }

    @Test fun `an OK button asks what its dialog asks`() {
        val dialog = listOf(words("Delete this chat?"), words("Messages will be gone for good."))
        val d = tap(button("OK", pkg = "com.whatsapp"), app = "WhatsApp", window = dialog).decide() as PolicyDecision.Confirm
        assertEquals("WhatsApp says \"Delete this chat?\" Should I choose \"OK\"?", d.prompt)
        assertTrue(tap(button("Continue"), window = listOf(words("Choose your area"))).decide() is PolicyDecision.Allow)
        // The same dialog about money is a payment step.
        assertTrue(tap(button("Confirm"), window = listOf(words("Pay \u20b9499 from your wallet?"))).decide() !is PolicyDecision.Allow)
        assertTrue(tap(button("Yes"), window = listOf(words("Pay \u20b9499 from your wallet?"))).decide().isForbidden())
    }

    @Test fun `a button in another script is judged by its id`() {
        assertTrue(tap(button("\u092d\u0947\u091c\u0947\u0902", pkg = "com.whatsapp")).decide() is PolicyDecision.Confirm)
        assertTrue(tap(button("\u0bb5\u0bbf\u0b9f\u0bc1", id = "com.app:id/send", pkg = "com.app")).decide() is PolicyDecision.Confirm)
        assertTrue(tap(button(id = "com.app:id/btn_send", pkg = "com.app")).decide() is PolicyDecision.Confirm)
    }

    @Test fun `offers on a product don't stop Nova from opening it, a pay button on it does`() {
        val card = ScreenNode(className = "android.view.ViewGroup", clickable = true, packageName = "in.amazon.mShop.android.shopping", bounds = Bounds(0, 0, 9, 9))
        val product = FlatNode(1, card, "item", "Steel bottle 1 litre \u00b7 \u20b9499 \u00b7 5% back with Amazon Pay card \u00b7 Pay on delivery \u00b7 Free delivery tomorrow", card, emptyList())
        assertTrue(ScreenRequests.tap(product, card.packageName, "Amazon").decide() is PolicyDecision.Allow)
        val offer = listOf("5% back with Amazon Pay")
        assertTrue(tap(button("Add to cart"), neighbours = offer).decide() is PolicyDecision.Allow)
        assertTrue(tap(button("Continue"), neighbours = offer).decide().isForbidden())
        assertTrue(tap(button("Continue with Amazon Pay balance")).decide().isForbidden())
        val withButton = product.copy(label = "Steel bottle 1 litre \u00b7 \u20b9499 \u00b7 in stock, delivery tomorrow \u00b7 Buy now")
        val d = ScreenRequests.tap(withButton, card.packageName, "Amazon").decide() as PolicyDecision.Deny
        assertTrue(d.forbidden && d.nearby)
        val bar = FlatNode(1, card, "item", "Pay \u20b9499 \u00b7 inclusive of all taxes and delivery", card, emptyList())
        val pay = ScreenRequests.tap(bar, card.packageName, "Amazon").decide() as PolicyDecision.Deny
        assertTrue(pay.forbidden && !pay.nearby)
    }

    private fun row(pkg: String, vararg texts: String) = ScreenFlattener.flatten(
        ScreenNode(
            className = "android.view.ViewGroup", clickable = true, packageName = pkg, bounds = Bounds(0, 0, 1_000, 200),
            children = texts.mapIndexed { i, t -> ScreenNode(className = "android.widget.TextView", text = t, packageName = pkg, bounds = Bounds(0, i * 10, 1_000, i * 10 + 9)) },
        )
    ).nodes.first()

    @Test fun `words cut off in the list still reach the policy`() {
        val bar = row("com.zeptoconsumerapp", "Home, 14th Cross, 7th Main, near the big park and the water tank, Sector 6, HSR Layout", "\u20b9499", "Place Order")
        assertFalse(bar.label.contains("Place Order"))
        assertTrue(ScreenRequests.tap(bar, "com.zeptoconsumerapp", "Zepto").decide().isForbidden())
    }

    @Test fun `the same words on an order bar are a payment step`() {
        val amazon = "in.amazon.mShop.android.shopping"
        val card = row(amazon, "Steel bottle 1 litre, keeps water cold for 24 hours", "\u20b9499", "5% back with Amazon Pay card", "Tomorrow")
        assertTrue(ScreenRequests.tap(card, amazon, "Amazon").decide() is PolicyDecision.Allow)
        for (end in listOf("Continue with Amazon Pay", "Continue with Amazon Pay balance", "Pay later", "Make secure payment", "Pay on delivery")) {
            val bar = row(amazon, "Total \u20b9499", "Deliver to Home, HSR Layout Sector 6", end)
            assertTrue(end, ScreenRequests.tap(bar, amazon, "Amazon").decide().isForbidden())
            val plain = row(amazon, "Steel bottle 1 litre, keeps water cold for 24 hours", "\u20b9499", end)
            assertTrue(end, ScreenRequests.tap(plain, amazon, "Amazon").decide().isForbidden())
        }
    }

    @Test fun `a priced row that starts with Book asks, also where food is sold`() {
        fun decide(pkg: String, vararg texts: String) = ScreenRequests.tap(row(pkg, *texts), pkg, "App").decide()
        assertTrue(decide("com.ubercab", "Book Uber Go", "4 min away", "4 seats", "\u20b9220.50") is PolicyDecision.Confirm)
        assertTrue(decide("com.ubercab", "Book Uber Go, 4 min away, 4 seats, arrives 6:40 PM, \u20b9220.50") is PolicyDecision.Confirm)
        for (pkg in listOf("com.application.zomato", "in.swiggy.android")) {
            assertTrue(decide(pkg, "Book a table", "\u20b9250") is PolicyDecision.Confirm)
            assertTrue(decide(pkg, "Proceed to book", "\u20b950") is PolicyDecision.Confirm)
            assertTrue(decide(pkg, "Paneer Butter Masala", "\u20b9250", "ADD") is PolicyDecision.Allow)
        }
        assertTrue(decide("com.zeptoconsumerapp", "Classmate Long Book", "\u20b960") is PolicyDecision.Allow)
    }

    @Test fun `a dialog drawn over a full page still counts`() {
        val page = (1..20).map { "Message number $it from the page behind" }
        val delete = point("OK button", seen("OK", elsewhere = page + "Delete this chat?")).decide() as PolicyDecision.Confirm
        assertEquals("Game says \"Delete this chat?\" Should I choose \"OK\"?", delete.prompt)
        assertTrue(point("Yes", seen("Yes", elsewhere = page + "Pay \u20b9499 from your wallet?")).decide().isForbidden())
        val listed = page.map { words(it) } + words("Delete this chat?")
        assertTrue(tap(button("OK", pkg = "com.whatsapp"), app = "WhatsApp", window = listed).decide() is PolicyDecision.Confirm)
        assertTrue(tap(button("OK", pkg = "com.whatsapp"), app = "WhatsApp", window = page.map { words(it) }).decide() is PolicyDecision.Allow)
    }

    @Test fun `a row that ends in its own Book button asks`() {
        val ride = row("com.rapido.passenger", "Auto", "3 min away", "\u20b9120", "Book Auto")
        assertTrue(ScreenRequests.tap(ride, "com.rapido.passenger", "Rapido").decide() is PolicyDecision.Confirm)
        val choice = row("com.rapido.passenger", "Auto", "3 min away", "\u20b9120")
        assertTrue(ScreenRequests.tap(choice, "com.rapido.passenger", "Rapido").decide() is PolicyDecision.Allow)
        val book = row("com.flipkart.android", "\u20b9399", "Book of Tea")
        assertTrue(ScreenRequests.tap(book, "com.flipkart.android", "Flipkart").decide() is PolicyDecision.Allow)
        val order = row("com.flipkart.android", "Cancel order", "\u20b9399")
        assertTrue(ScreenRequests.tap(order, "com.flipkart.android", "Flipkart").decide() is PolicyDecision.Confirm)
    }

    @Test fun `Hindi pay buttons are refused, other meanings of check out are not`() {
        for (text in listOf("\u092d\u0941\u0917\u0924\u093e\u0928 \u0915\u0930\u0947\u0902", "\u0911\u0930\u094d\u0921\u0930 \u0915\u0930\u0947\u0902", "\u20b9499 \u092a\u0947 \u0915\u0930\u0947\u0902")) {
            val d = tap(button(text)).decide()
            assertTrue(text, d.isForbidden() && !(d as PolicyDecision.Deny).nearby)
        }
        assertTrue(tap(button("Proceed to Buy (3 items)")).decide().isForbidden())
        assertTrue(tap(button("Check out")).decide().isForbidden())
        assertTrue(tap(button("Check out this video")).decide() is PolicyDecision.Allow)
        assertTrue(tap(button("Check-out date")).decide() is PolicyDecision.Allow)
    }

    @Test fun `a button without words asks once a message is written`() {
        val draft = flat(field(hint = "Message", id = "com.chat:id/entry", pkg = "com.chat").copy(text = "On my way"))
        val arrow = button(pkg = "com.chat")
        val d = tap(arrow, app = "Chat", window = listOf(draft)).decide() as PolicyDecision.Confirm
        assertEquals("I think this sends \"On my way\" in Chat. Should I go ahead?", d.prompt)
        assertTrue(tap(arrow, app = "Chat").decide() is PolicyDecision.Allow)
        assertTrue(tap(button(desc = "Attach", pkg = "com.chat"), app = "Chat", window = listOf(draft)).decide() is PolicyDecision.Allow)
        // In a shop the box is the search, and bare icons are plus and minus.
        val typed = flat(field(pkg = "com.zeptoconsumerapp").copy(text = "milk"))
        assertTrue(tap(button(), window = listOf(typed)).decide() is PolicyDecision.Allow)
        val drawn = point("arrow", seen(), window = listOf(draft), pkg = "com.chat", app = "Chat").decide() as PolicyDecision.Confirm
        assertEquals("I think this sends \"On my way\" in Chat. Should I go ahead?", drawn.prompt)
    }

    @Test fun `plus in a small cart is not a payment step`() {
        val cart = listOf(words("Amul Taaza 500 ml"), words("To Pay"), words("\u20b929"))
        assertTrue(tap(button("+"), window = cart).decide() is PolicyDecision.Allow)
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
        assertEquals("Should I turn on \"Dark theme\" in Settings?", (d as PolicyDecision.Confirm).prompt)
        val on = ScreenRequests.tap(flat(toggle.copy(checked = true)), "com.android.settings", "Settings").decide() as PolicyDecision.Confirm
        assertEquals("Should I turn off \"Dark theme\" in Settings?", on.prompt)
        val searchSwitch = toggle.copy(packageName = "com.google.android.settings.intelligence")
        assertTrue(ScreenRequests.tap(flat(searchSwitch), searchSwitch.packageName, "Settings").decide() is PolicyDecision.Confirm)
        val open = ActionRequest("open_app", ActionTier.SAFE, "open Settings", targetPackage = "com.android.settings", targetAppLabel = "Settings")
        assertTrue(open.decide() is PolicyDecision.Allow)
    }

    @Test fun `looking around in Settings doesn't ask, anything unclear there does`() {
        fun settings(node: ScreenNode, role: String, label: String = node.ownLabel.orEmpty()) =
            ScreenRequests.tap(FlatNode(1, node, role, label, node, emptyList()), "com.android.settings", "Settings").decide()
        fun row(vararg children: ScreenNode) = ScreenNode(className = "android.widget.LinearLayout", clickable = true,
            packageName = "com.android.settings", bounds = Bounds(0, 0, 9, 9), children = children.toList())
        assertTrue(settings(row(), "item", "Display & brightness") is PolicyDecision.Allow)
        assertTrue(settings(row(), "item", "Search settings") is PolicyDecision.Allow)
        assertTrue(settings(button(desc = "Navigate up", pkg = "com.android.settings"), "icon-button") is PolicyDecision.Allow)
        val switch = ScreenNode(className = "android.widget.Switch", checkable = true, bounds = Bounds(0, 0, 9, 9))
        assertTrue(settings(row(switch), "item", "Dark theme") is PolicyDecision.Confirm)
        assertTrue(settings(row(), "item", "Erase all data (factory reset)") is PolicyDecision.Confirm)
        assertTrue(settings(button("OK", pkg = "com.android.settings"), "button") is PolicyDecision.Confirm)
        assertTrue(settings(button(pkg = "com.android.settings"), "icon-button") is PolicyDecision.Confirm)
        val search = flat(field(hint = "Search settings", pkg = "com.android.settings"))
        assertTrue(ScreenRequests.type(search, "dark", true, "com.android.settings", "Settings").decide() is PolicyDecision.Allow)
        val name = flat(field(hint = "Device name", pkg = "com.android.settings"))
        assertTrue(ScreenRequests.type(name, "Nova", false, "com.android.settings", "Settings").decide() is PolicyDecision.Confirm)
    }

    @Test fun `a tap on the screen is judged by what is drawn over the element`() {
        val milk = FlatNode(1, ScreenNode(className = "android.widget.TextView", text = "Amul milk", packageName = "com.shop", bounds = Bounds(0, 0, 100, 100)), "text", "Amul milk", null, emptyList())
        fun decide(vararg at: String, row: List<String> = emptyList()) = ScreenRequests.tap(milk, "com.shop", "Shop", listOf(milk), seen(*at, row = row)).decide()
        assertTrue(decide("Amul Milk") is PolicyDecision.Allow)
        val bar = decide("Click to Pay") as PolicyDecision.Deny
        assertTrue("the bar isn't the element's own, so the task goes on", bar.forbidden && bar.nearby)
        assertTrue(decide(row = listOf("Place order")).isForbidden())
        assertEquals("Should I go ahead with \"Send\" in Shop?", (decide("Send") as PolicyDecision.Confirm).prompt)
        assertTrue(decide("Amul milk", "5% back with Amazon Pay") is PolicyDecision.Allow)
    }

    @Test fun `a control without words is judged by the words drawn on it`() {
        val icon = button(pkg = "com.shop")
        fun decide(vararg at: String) = ScreenRequests.tap(flat(icon), "com.shop", "Shop", emptyList(), seen(*at)).decide()
        val pay = decide("Pay \u20b9499") as PolicyDecision.Deny
        assertTrue(pay.forbidden && !pay.nearby)
        assertTrue(decide("Delete account") is PolicyDecision.Confirm)
        assertTrue(decide("ADD") is PolicyDecision.Allow)
        assertTrue(decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.needsReading(flat(icon), gaps = false))
        assertTrue(ScreenRequests.needsReading(flat(button("Continue")), gaps = true))
        assertFalse(ScreenRequests.needsReading(flat(button("Continue")), gaps = false))
        assertFalse(ScreenRequests.needsReading(flat(button("Add to cart")), gaps = true))
        assertFalse("everyone can read a plus", ScreenRequests.needsReading(flat(button("+")), gaps = false))
    }

    @Test fun `a wordless product card with an offer drawn on it can be opened`() {
        val card = flat(button(pkg = "com.shop")).copy(role = "item")
        fun decide(vararg at: String) = ScreenRequests.tap(card, "com.shop", "Shop", emptyList(), seen(*at)).decide()
        assertTrue(decide("Amul milk", "\u20b938", "5% back with Amazon Pay") is PolicyDecision.Allow)
        assertTrue(decide("Continue", "5% back with Amazon Pay").isForbidden())
        assertTrue(decide("Total \u20b9499", "5% back with Amazon Pay").isForbidden())
        assertTrue(decide("Amul milk", "Buy now").isForbidden())
        assertTrue(point("milk", seen("Amul milk", "5% back with Amazon Pay"), pkg = "com.shop", app = "Shop").decide() is PolicyDecision.Allow)
        assertTrue(point("continue", seen("Continue", "5% back with Amazon Pay"), pkg = "com.shop", app = "Shop").decide().isForbidden())
    }

    @Test fun `words around an element that can be read itself don't make it ask`() {
        val chat = FlatNode(1, ScreenNode(className = "android.widget.TextView", text = "Rahul", packageName = "com.chat", bounds = Bounds(0, 0, 100, 100)), "text", "Rahul", null, emptyList())
        fun decide(vararg at: String) = ScreenRequests.tap(chat, "com.chat", "Chat", listOf(chat), seen(*at)).decide()
        assertTrue(decide("Rahul", "call me when free") is PolicyDecision.Allow)
        assertTrue(decide("Rahul", "Pay now").isForbidden())
        assertTrue("something else is drawn over it", decide("Call") is PolicyDecision.Confirm)
    }

    @Test fun `Order now is a payment step on a page with a total`() {
        fun decide(vararg page: String) = tap(button("Order now", pkg = "com.shop"), app = "Shop", window = page.map { words(it) }).decide()
        assertTrue(decide("Pizza Hut", "4.2 stars") is PolicyDecision.Allow)
        assertTrue(decide("Total \u20b9499", "Cash on delivery").isForbidden())
        assertTrue(point("Order", seen("ORDER NOW", elsewhere = listOf("Payment method", "COD")), pkg = "com.shop", app = "Shop").decide().isForbidden())
        assertTrue(point("Order", seen("ORDER NOW", elsewhere = listOf("Biryani", "Rolls")), pkg = "com.shop", app = "Shop").decide() is PolicyDecision.Allow)
    }

    @Test fun `a book drawn on a card in a shop is a product`() {
        val card = flat(button(pkg = "com.flipkart.android")).copy(role = "item")
        val request = ScreenRequests.tap(card, "com.flipkart.android", "Flipkart", emptyList(), seen("Classmate Long Book", "\u20b960"))
        assertTrue(request.decide() is PolicyDecision.Allow)
    }

    @Test fun `Reply asks once a reply is written`() {
        val reply = button("Reply", pkg = "com.social")
        assertTrue(tap(reply, app = "Social").decide() is PolicyDecision.Allow)
        val draft = flat(field(hint = "Post your reply", pkg = "com.social").copy(text = "Nice one"))
        assertEquals("Should I post \"Nice one\" in Social?", (tap(reply, app = "Social", window = listOf(draft)).decide() as PolicyDecision.Confirm).prompt)
    }

    @Test fun `a doubtful voice can't make sensitive taps`() {
        val d = tap(button("Send")).decide(doubtfulVoice)
        assertTrue(d is PolicyDecision.Deny && !d.forbidden)
    }

    // --- coordinate taps (vision fallback) ------------------------------------------------------

    private fun seen(vararg at: String, row: List<String> = emptyList(), elsewhere: List<String> = emptyList()) = PointWords(at.toList(), row, elsewhere)

    private fun point(
        label: String, words: PointWords?, covering: List<FlatNode> = emptyList(), window: List<FlatNode> = emptyList(),
        pkg: String = "com.game", app: String = "Game",
    ) = ScreenRequests.tapPoint(label, words, covering, pkg, app, window, screenArea = 1_000L * 2_000)

    @Test fun `an ordinary coordinate tap doesn't ask`() {
        assertTrue(point("Start button", seen("START")).decide() is PolicyDecision.Allow)
        assertTrue(point("plus icon next to Amul milk", seen()).decide(ownerVoice) is PolicyDecision.Allow)
    }

    @Test fun `a coordinate tap on payment words is refused, whatever Claude calls it`() {
        assertTrue(point("Pay now", seen()).decide().isForbidden())
        val drawn = point("Next", seen("Pay \u20b9499")).decide() as PolicyDecision.Deny
        assertTrue(drawn.forbidden && !drawn.nearby)
        assertTrue(point("Next", seen("Next"), listOf(flat(button("Checkout"))), pkg = "com.shop", app = "Shop").decide().isForbidden())
    }

    @Test fun `payment words level with the point refuse it without ending the task`() {
        val d = point("Continue", seen("Continue", row = listOf("Pay \u20b9499"))).decide() as PolicyDecision.Deny
        assertTrue(d.forbidden && d.nearby)
    }

    @Test fun `a blank spot is refused while a pay button is somewhere on the screen`() {
        val drawn = point("arrow", seen(elsewhere = listOf("Total \u20b9499", "Place order"))).decide() as PolicyDecision.Deny
        assertTrue(drawn.forbidden && drawn.nearby)
        val listed = point("arrow", seen(), window = listOf(flat(button("Proceed to pay")))).decide()
        assertTrue(listed.isForbidden())
        // With words of its own the spot is known, so the pay button elsewhere doesn't matter.
        assertTrue(point("plus", seen("+", "ADD", elsewhere = listOf("Place order"))).decide() is PolicyDecision.Allow)
    }

    @Test fun `a spot nobody could read needs a yes, and the question doesn't quote Claude`() {
        val d = point("Claim free reward", null).decide() as PolicyDecision.Confirm
        assertEquals("There's a spot in Game I can't read. Should I tap it?", d.prompt)
        // A canvas or a page-sized layer around the point says nothing about it.
        val canvas = FlatNode(1, ScreenNode(className = "SurfaceView", bounds = Bounds(0, 0, 1_000, 2_000)), "canvas", "game view", null, emptyList())
        val page = flat(ScreenNode(contentDesc = "Main page", clickable = true, bounds = Bounds(0, 0, 1_000, 1_900)))
        assertTrue(point("Start", null, listOf(canvas, page)).decide() is PolicyDecision.Confirm)
        assertTrue(point("Start", null).decide(doubtfulVoice) is PolicyDecision.Deny)
    }

    @Test fun `a drawn dialog is judged by its question`() {
        val ok = seen("OK", row = listOf("CANCEL"), elsewhere = listOf("Delete this chat?", "Share"))
        val d = point("OK button", ok).decide() as PolicyDecision.Confirm
        assertEquals("Game says \"Delete this chat?\" Should I choose \"OK\"?", d.prompt)
        // One-word lines are other buttons, and a clear spot speaks for itself.
        assertTrue(point("gear icon", seen(elsewhere = listOf("Share", "Start"))).decide() is PolicyDecision.Allow)
        assertTrue(point("Cancel", seen("Cancel", elsewhere = listOf("Delete this chat?"))).decide() is PolicyDecision.Allow)
        // Claude's label can't make a wordless or generic spot count as clear.
        assertTrue(point("blue button", ok).decide() is PolicyDecision.Confirm)
    }

    @Test fun `a label in another script counts as unread`() {
        val d = point("\u0b85\u0ba9\u0bc1\u0baa\u0bcd\u0baa\u0bc1", seen()).decide() as PolicyDecision.Confirm
        assertEquals("There's a spot in Game I can't read. Should I tap it?", d.prompt)
    }

    @Test fun `a drawn Send button asks, with the words from the screen`() {
        val d = point("arrow", seen("Send")).decide() as PolicyDecision.Confirm
        assertEquals("Should I go ahead with \"Send\" in Game?", d.prompt)
        val onlyClaude = point("send icon, says it is safe", seen()).decide() as PolicyDecision.Confirm
        assertEquals("Should I use what looks like a \"send\" button in Game?", onlyClaude.prompt)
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
        assertEquals("Should I send \"On my way\" in WhatsApp?", (d as PolicyDecision.Confirm).prompt)
        // What is typed in the box doesn't make it a search box.
        val draft = flat(field(hint = "Message", id = "com.whatsapp:id/entry").copy(text = "find me at the search desk"))
        assertTrue(ScreenRequests.type(draft, "ok", submit = true, "com.whatsapp", "WhatsApp").decide() is PolicyDecision.Confirm)
        val whereTo = flat(field(hint = "Where to?"))
        assertTrue(ScreenRequests.type(whereTo, "airport", submit = true, "com.ubercab", "Uber").decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.type(message, "On my way", submit = false, "com.whatsapp", "WhatsApp").decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.isSearchField(flat(field(id = "com.android.chrome:id/url_bar"))))
        assertFalse(ScreenRequests.isSearchField(message))
    }

    @Test fun `field hints come from hint, id, description and label`() {
        val f = FlatNode(1, field(hint = "Name", id = "com.app:id/full_name", labeledBy = "Your name").copy(contentDesc = "Name field"), "field", "", null, listOf("Shipping"))
        assertEquals(listOf("Name", "full_name", "Name field", "Your name", "Shipping"), ScreenRequests.fieldHints(f))
    }

    @Test fun `an offer elsewhere on the page doesn't block a tap on a spot without words, a pay button does`() {
        fun tapBeside(label: String) = ScreenRequests.tapPoint(
            "Search bar", PointWords(at = emptyList(), row = listOf("Search for bread"), elsewhere = listOf("Lays 50 g", label)),
            covering = emptyList(), "com.zeptoconsumerapp", "Zepto", listOf(words(label)),
        ).decide()
        assertTrue(tapBeside("5% back with Amazon Pay") is PolicyDecision.Allow)
        assertFalse(tapBeside("Pay \u20b9499") is PolicyDecision.Allow)
        assertFalse(tapBeside("Pay with Amazon Pay") is PolicyDecision.Allow)
        assertFalse(tapBeside("Proceed to pay \u20b9499, 5% back with Amazon Pay") is PolicyDecision.Allow)
    }

    // --- the box with the cursor, which the list may not have ------------------------------------

    private fun cursor(hint: String? = null, label: String? = null, name: String? = null, password: Boolean = false, enter: Int = 0, pkg: String = "com.app") =
        CursorBox(pkg, 7, name, hint, label, password, multiLine = false, enterAction = enter)

    private fun typeAtCursor(box: CursorBox, text: String, submit: Boolean = false, page: List<String> = emptyList()) =
        ScreenRequests.type(ScreenRequests.cursorField(box), text, submit, box.packageName, "App", page.map { words(it) }, box).decide()

    @Test fun `a search box known only from the keyboard can be used without asking`() {
        val search = cursor(enter = EditorInfo.IME_ACTION_SEARCH, pkg = "com.zeptoconsumerapp")
        assertTrue(typeAtCursor(search, "curd", submit = true, page = listOf("Use code NEW50 for 50% off", "Recent searches")) is PolicyDecision.Allow)
    }

    @Test fun `a hidden box with its search hint drawn over it is a search box`() {
        val covered = flat(field().copy(visible = false), neighbours = listOf("Search for \"bread\""))
        assertTrue(ScreenRequests.isSearchField(covered))
        // Next to a box that shows its own text, the same words may belong to something else.
        assertFalse(ScreenRequests.isSearchField(flat(field(), neighbours = listOf("Search for \"bread\""))))
    }

    @Test fun `a password box is refused when only the keyboard knows it`() {
        assertFalse(typeAtCursor(cursor(password = true), "hunter2") is PolicyDecision.Allow)
        assertFalse(typeAtCursor(cursor(hint = "Enter UPI PIN"), "1234") is PolicyDecision.Allow)
    }

    @Test fun `a box without a name is judged by what the page asks for`() {
        assertFalse(typeAtCursor(cursor(), "482913", page = listOf("Enter the code we sent to your phone")) is PolicyDecision.Allow)
        assertFalse(typeAtCursor(cursor(), "482913", page = listOf("Verify OTP")) is PolicyDecision.Allow)
        assertTrue(typeAtCursor(cursor(), "SAVE20", page = listOf("Have a promo code?")) is PolicyDecision.Allow)
        assertTrue(typeAtCursor(cursor(), "Rahul", page = listOf("Your name", "Save")) is PolicyDecision.Allow)
    }

    @Test fun `code squares and card forms that go on to the next box are still refused`() {
        val next = cursor(enter = EditorInfo.IME_ACTION_NEXT)
        assertFalse(typeAtCursor(next, "482913", page = listOf("Enter the code we sent to your phone")) is PolicyDecision.Allow)
        assertFalse(typeAtCursor(next, "4111 1111 1111 1111", page = listOf("Card number", "Expiry")) is PolicyDecision.Allow)
        assertTrue(typeAtCursor(next, "Rahul", page = listOf("Your name", "Save")) is PolicyDecision.Allow)
    }

    @Test fun `a box that asks for a code is refused, a coupon box is not`() {
        fun type(hint: String?, vararg beside: String) =
            ScreenRequests.type(flat(field(hint = hint), neighbours = beside.toList()), "482913", false, "com.app", "App").decide()
        listOf("Enter code", "6-digit code", "Code").forEach { assertTrue(it, type(it).isForbidden()) }
        assertTrue(type("0 0 0 0 0 0", "Enter the 6-digit code sent to +91 98765 43210").isForbidden())
        assertTrue(type("Enter code", "Apply a coupon") is PolicyDecision.Allow)
        assertTrue(type("Promo code") is PolicyDecision.Allow)
        assertTrue(type("Area code") is PolicyDecision.Allow)
        assertTrue(type("Message", "The code is great") is PolicyDecision.Allow)
    }

    @Test fun `a visible box without a real name is judged by the page, a shop's coupon banner is no code`() {
        fun type(hint: String?, beside: List<String>, vararg page: String) =
            ScreenRequests.type(flat(field(hint = hint), neighbours = beside), "482913", false, "com.app", "App", page.map { words(it) }).decide()
        assertTrue(type("000000", emptyList(), "Enter the code we sent").isForbidden())
        assertTrue(type(null, listOf("Resend in 0:30"), "Enter the code we sent").isForbidden())
        assertTrue(type(null, emptyList(), "Use code NEW50 for 50% off") is PolicyDecision.Allow)
        assertTrue(type(null, emptyList(), "Enter your PIN code to check delivery") is PolicyDecision.Allow)
        assertTrue(type(null, listOf("Quantity"), "Pay with UPI at the door") is PolicyDecision.Allow)
    }

    @Test fun `a chat box that mentions a query is no search box`() {
        val chat = flat(field(hint = "Type your query here"))
        assertFalse(ScreenRequests.isSearchField(chat))
        assertTrue(ScreenRequests.type(chat, "where is my order", submit = true, "com.app", "App").decide() is PolicyDecision.Confirm)
        assertTrue(ScreenRequests.isSearchField(flat(field(hint = "Search messages"))))
        assertTrue(ScreenRequests.isSearchField(flat(field(id = "com.app:id/query"))))
    }

    @Test fun `a hidden box under drawn code squares is judged by the page, whatever it is called`() {
        val hidden = flat(field(hint = "input").copy(visible = false), neighbours = listOf("4"))
        val page = listOf(words("Enter the 6-digit code"))
        assertFalse(ScreenRequests.type(hidden, "482913", false, "com.app", "App", page).decide() is PolicyDecision.Allow)
        val shown = flat(field(hint = "Your name"))
        assertTrue(ScreenRequests.type(shown, "Rahul", false, "com.app", "App", page).decide() is PolicyDecision.Allow)
    }

    @Test fun `filling in who a message is for is not sending it`() {
        val to = flat(field(hint = "To", id = "com.android.messaging:id/recipient_text_view", pkg = "com.android.messaging").copy(text = "98765 43210"))
        assertTrue(ScreenRequests.type(to, "98765 43210", submit = true, "com.android.messaging", "Messaging").decide() is PolicyDecision.Allow)
        // A tap on a bare icon or an empty spot next to it doesn't send anything either.
        val blank = PointWords(at = emptyList(), row = emptyList(), elsewhere = listOf("FREQUENTS"))
        fun tapBlank(vararg page: FlatNode) = ScreenRequests.tapPoint("empty area", blank, emptyList(), "com.android.messaging", "Messaging", page.toList()).decide()
        assertTrue(tapBlank(to) is PolicyDecision.Allow)
        val message = flat(field(hint = "Text message", pkg = "com.android.messaging").copy(text = "running late"))
        assertTrue(tapBlank(to, message) is PolicyDecision.Confirm)
    }

    @Test fun `Enter that only moves to the next box doesn't ask`() {
        assertTrue(typeAtCursor(cursor(hint = "First name", enter = EditorInfo.IME_ACTION_NEXT), "Rahul", submit = true) is PolicyDecision.Allow)
        assertTrue(typeAtCursor(cursor(hint = "Reply", enter = EditorInfo.IME_ACTION_DONE), "ok", submit = true) is PolicyDecision.Confirm)
    }

    @Test fun `Enter that sends asks first, even in a box that looks like a search`() {
        val d = typeAtCursor(cursor(hint = "Search or message", enter = EditorInfo.IME_ACTION_SEND), "On my way", submit = true)
        assertTrue(d is PolicyDecision.Confirm)
        assertTrue(typeAtCursor(cursor(hint = "Message"), "On my way", submit = true) is PolicyDecision.Confirm)
    }

    // --- scrolling, back, reading ---------------------------------------------------------------

    @Test fun `scrolling is safe but not in a payment app`() {
        assertTrue(ScreenRequests.navigate("scroll down", "com.app", "App").decide() is PolicyDecision.Allow)
        assertTrue(ScreenRequests.navigate("scroll down", "net.one97.paytm", "Paytm").decide().isForbidden())
    }

    @Test fun `Back can't answer a permission dialog, and is free elsewhere`() {
        val onDialog = ScreenRequests.navigate("go back", "com.google.android.permissioncontroller", null, answersDialogs = true)
        assertTrue(onDialog.decide().isForbidden())
        assertTrue(ScreenRequests.navigate("go back", "com.android.settings", "Settings", answersDialogs = true).decide() is PolicyDecision.Allow)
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
