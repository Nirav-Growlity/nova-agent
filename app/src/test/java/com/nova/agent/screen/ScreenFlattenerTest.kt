package com.nova.agent.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFlattenerTest {

    private val screen = Bounds(0, 0, 1080, 2400)

    private fun text(t: String, b: Bounds = Bounds(0, 0, 100, 50), visible: Boolean = true) =
        ScreenNode(className = "android.widget.TextView", text = t, bounds = b, visible = visible, packageName = "com.app")

    private fun root(vararg children: ScreenNode) =
        ScreenNode(className = "android.widget.FrameLayout", bounds = screen, packageName = "com.app", children = children.toList())

    private fun flatten(r: ScreenNode) = ScreenFlattener.flatten(r, "com.app", "App", 1080, 2400)

    @Test fun `a clickable row reads as one element with its texts merged`() {
        val row = ScreenNode(
            className = "android.view.ViewGroup", clickable = true, bounds = Bounds(0, 100, 1080, 250), packageName = "com.app",
            children = listOf(text("Shruti Rao"), text("See you at 6")),
        )
        val snap = flatten(root(row, text("Chats"), text("Calls")))
        val first = snap.nodes.first()
        assertEquals("item", first.role)
        assertEquals("Shruti Rao · See you at 6", first.label)
        assertSame(row, first.clickTarget)
        // The merged texts don't show up again on their own.
        assertEquals(listOf("Shruti Rao · See you at 6", "Chats", "Calls"), snap.nodes.map { it.label })
        assertEquals(listOf(1, 2, 3), snap.nodes.map { it.ref })
    }

    @Test fun `invisible and zero-size nodes are dropped`() {
        val snap = flatten(root(text("Shown"), text("Hidden", visible = false), text("Empty", Bounds(0, 0, 0, 0)), text("Also shown")))
        assertEquals(listOf("Shown", "Also shown"), snap.nodes.map { it.label })
    }

    @Test fun `visible things inside a hidden or empty container are listed`() {
        // React Native draws a header in a wrapper that has no size, or that counts as hidden.
        val search = ScreenNode(className = "android.widget.EditText", contentDesc = "Search", editable = true, clickable = true, bounds = Bounds(180, 212, 857, 273))
        val back = ScreenNode(className = "android.widget.Button", contentDesc = "Back", clickable = true, bounds = Bounds(86, 210, 152, 277))
        for (wrapper in listOf(
            ScreenNode(className = "android.view.ViewGroup", bounds = Bounds(0, 0, 1080, 0), children = listOf(back, search)),
            ScreenNode(className = "android.view.ViewGroup", bounds = Bounds(0, 0, 1080, 300), visible = false, children = listOf(back, search)),
        )) {
            val snap = flatten(root(text("Recent searches"), wrapper, text("eggs"), text("cookies")))
            assertEquals(listOf("Recent searches", "Back", "Search", "eggs", "cookies"), snap.nodes.map { it.label })
        }
    }

    @Test fun `a hidden container is never what a tap clicks`() {
        val wrapper = ScreenNode(className = "android.view.ViewGroup", clickable = true, visible = false, bounds = Bounds(0, 0, 1080, 300), children = listOf(text("Offer")))
        assertNull(flatten(root(wrapper, text("a"), text("b"))).nodes.first { it.label == "Offer" }.clickTarget)
    }

    @Test fun `a hidden text box is listed only where the app draws its text`() {
        fun box(b: Bounds) = ScreenNode(className = "android.widget.EditText", contentDesc = "Search", editable = true, clickable = true, visible = false, bounds = b)
        val drawn = text("curd", Bounds(180, 209, 763, 276))
        val covered = flatten(root(box(Bounds(180, 209, 763, 276)), drawn, text("a"), text("b")))
        val field = covered.nodes.first { it.role == "field" }
        assertTrue("curd" in field.neighbours)
        // A page kept alive behind this one: nothing is drawn where its box is.
        assertTrue(flatten(root(box(Bounds(0, 900, 1080, 1000)), drawn, text("a"), text("b"))).nodes.none { it.role == "field" })
    }

    @Test fun `texts that only repeat what is around them are not sent, but the policy still has them`() {
        val bar = ScreenNode(className = "android.view.ViewGroup", contentDesc = "Shop for, \u20b9149", bounds = Bounds(0, 2000, 1080, 2100),
            children = listOf(text("Shop for", Bounds(50, 2010, 200, 2060)), text("\u20b9149", Bounds(210, 2010, 300, 2060))))
        val snap = flatten(root(bar, text("Home", Bounds(0, 2200, 100, 2250)), text("Shop for", Bounds(0, 100, 200, 150))))
        assertEquals(4, snap.nodes.count { "Shop for" in it.label || "149" in it.label })
        assertEquals("only the bar and the title elsewhere", 2, snap.rendered.lines().count { "Shop for" in it })
    }

    @Test fun `ids lose the codes that cost tokens and say nothing`() {
        assertEquals("product-card-add-button", ScreenFlattener.shortId("product-card-add-button4b0a3db9-bb0f-49d4-bdf3-2c39db3b1e05"))
        assertEquals("homepage-search-box", ScreenFlattener.shortId("homepage-search-box"))
        assertNull(ScreenFlattener.shortId("4b0a3db9-bb0f-49d4-bdf3-2c39db3b1e05"))
    }

    @Test fun `positions are the middle of the element in the picture's pixels`() {
        val frame = Frame(left = 0, top = 100, scale = 0.5f)
        val node = text("Hello", Bounds(200, 300, 400, 500))
        assertTrue(ScreenFlattener.line(flatten(root(node, text("a"), text("b"))).nodes[0], frame).endsWith("@150,150"))
        assertEquals(300 to 400, frame.toScreen(150, 150))
    }

    @Test fun `a list with holes says so`() {
        val snap = ScreenFlattener.flatten(root(text("a"), text("b"), text("c")), "com.app", "App", 1080, 2400, gaps = ReadGaps(missing = 3))
        assertTrue(snap.rendered.contains("incomplete"))
    }

    @Test fun `text only in the picture is listed without a number`() {
        val card = ScreenNode(className = "android.view.ViewGroup", clickable = true, contentDesc = "Bread", bounds = Bounds(0, 800, 500, 1600))
        val snap = flatten(root(card, text("a"), text("b")))
        val seen = SeenOnly.render(snap, listOf(
            SeenText("Search for bread", Bounds(180, 200, 700, 260), 0),
            SeenText("ZERO MAIDA", Bounds(100, 900, 300, 940), 1), // printed on the product
        ))
        assertTrue(seen, seen.contains("seen \"Search for bread\" @440,230"))
        assertFalse(seen.contains("MAIDA"))
        assertEquals("", SeenOnly.render(snap, emptyList()))
    }

    @Test fun `a control nested in a row keeps its own ref`() {
        val delete = ScreenNode(className = "android.widget.ImageButton", contentDesc = "Delete", clickable = true, bounds = Bounds(900, 100, 1000, 200))
        val row = ScreenNode(
            className = "android.view.ViewGroup", clickable = true, bounds = Bounds(0, 100, 1080, 250),
            children = listOf(text("Draft"), delete),
        )
        val snap = flatten(root(row, text("A"), text("B")))
        assertEquals("Draft", snap.nodes[0].label)
        assertEquals("Delete", snap.nodes[1].label)
        assertEquals("icon-button", snap.nodes[1].role)
        assertEquals(1, snap.nodes[1].inside)
        assertTrue(ScreenFlattener.line(snap.nodes[1]).contains(" in [1] "))
    }

    @Test fun `plain text inside a clickable ancestor taps the ancestor`() {
        // A scrolling list in between: texts under it are not merged but still tap their row.
        val label = text("Wi-Fi")
        val inner = ScreenNode(className = "android.widget.LinearLayout", bounds = Bounds(0, 0, 1080, 100), children = listOf(label))
        val row = ScreenNode(className = "android.widget.LinearLayout", longClickable = false, clickable = false, bounds = Bounds(0, 0, 1080, 100), children = listOf(inner))
        val clickableWrapper = ScreenNode(className = "android.widget.FrameLayout", clickable = false, bounds = screen, children = listOf(row))
        val snap = flatten(root(clickableWrapper, text("x"), text("y")))
        assertNull(snap.nodes.first { it.label == "Wi-Fi" }.clickTarget)

        val list = ScreenNode(className = "androidx.recyclerview.widget.RecyclerView", scrollable = true, clickable = false, bounds = screen,
            children = listOf(ScreenNode(className = "android.widget.LinearLayout", clickable = true, bounds = Bounds(0, 0, 1080, 100),
                children = listOf(text("Bluetooth")))))
        val snap2 = flatten(root(list, text("x"), text("y")))
        assertEquals("list", snap2.nodes[0].role)
        assertEquals("Bluetooth", snap2.nodes[1].label)
    }

    @Test fun `neighbours are the plain-text siblings, not other controls`() {
        val proceed = ScreenNode(className = "android.widget.Button", text = "Proceed", clickable = true, bounds = Bounds(0, 2000, 1080, 2100))
        val other = ScreenNode(className = "android.widget.Button", text = "Send money", clickable = true, bounds = Bounds(0, 1800, 1080, 1900))
        val bar = ScreenNode(
            className = "android.widget.LinearLayout", contentDesc = "Checkout bar", bounds = Bounds(0, 1800, 1080, 2400),
            children = listOf(text("Pay ₹499"), other, proceed),
        )
        val snap = flatten(root(bar, text("a"), text("b")))
        val p = snap.nodes.first { it.label == "Proceed" }
        assertTrue("Pay ₹499" in p.neighbours)
        assertTrue("Checkout bar" in p.neighbours)
        assertFalse("Send money" in p.neighbours)
    }

    @Test fun `switches render their state and the line format is compact`() {
        val sw = ScreenNode(className = "android.widget.Switch", text = "Dark theme", checkable = true, checked = true,
            viewId = "com.android.settings:id/switch_widget", bounds = Bounds(0, 300, 1080, 400))
        val snap = flatten(root(sw, text("Display"), text("Brightness")))
        assertEquals("[1] switch \"Dark theme\" id=switch_widget {tap,on} @540,350", ScreenFlattener.line(snap.nodes[0]))
    }

    @Test fun `fields show hint, edit and password flags`() {
        val field = ScreenNode(className = "android.widget.EditText", hint = "Password", editable = true, clickable = true, password = true,
            viewId = "com.app:id/pwd", bounds = Bounds(0, 500, 1080, 600))
        val line = ScreenFlattener.line(flatten(root(field, text("Sign in"), text("Help"))).nodes[0])
        assertTrue(line, line.startsWith("[1] field hint=\"Password\" id=pwd {tap,edit,password}"))
    }

    @Test fun `an empty or almost textless tree is unhelpful`() {
        assertNotNull(ScreenFlattener.flatten(null).unhelpfulReason)
        assertNotNull(flatten(root(text("Score: 10"))).unhelpfulReason)
        assertNull(flatten(root(text("One"), text("Two"), text("Three"))).unhelpfulReason)
    }

    @Test fun `a big canvas with nothing readable on it is unhelpful`() {
        val canvas = ScreenNode(className = "io.flutter.embedding.android.FlutterView", bounds = Bounds(0, 200, 1080, 2400))
        val snap = flatten(root(text("Menu", Bounds(0, 0, 200, 100)), text("Back", Bounds(200, 0, 400, 100)), text("Help", Bounds(400, 0, 600, 100)), canvas))
        assertNotNull(snap.unhelpfulReason)
        assertTrue(snap.rendered.contains("not useful"))
    }

    @Test fun `a web view with readable content inside is fine`() {
        val web = ScreenNode(className = "android.webkit.WebView", bounds = Bounds(0, 200, 1080, 2400),
            children = listOf(text("Headline", Bounds(0, 300, 1080, 400)), text("Story", Bounds(0, 400, 1080, 500)), text("More", Bounds(0, 500, 1080, 600))))
        assertNull(flatten(root(web)).unhelpfulReason)
    }

    @Test fun `long screens are capped by node count and characters`() {
        val many = (1..400).map { text("Item number $it with a fairly long description to fill the line", Bounds(0, it, 1080, it + 1)) }
        val snap = flatten(root(*many.toTypedArray()))
        assertEquals(ScreenFlattener.MAX_NODES, snap.nodes.size)
        assertTrue(snap.rendered.length <= ScreenFlattener.MAX_CHARS + 200)
        assertTrue(snap.rendered.contains("more elements"))
    }

    @Test fun `long labels are clipped to one line`() {
        val clipped = ScreenFlattener.clip("a\nb   " + "x".repeat(200))
        assertEquals(ScreenFlattener.MAX_LABEL, clipped.length)
        assertTrue(clipped.startsWith("a b x"))
        assertTrue(clipped.endsWith("…"))
    }
}
