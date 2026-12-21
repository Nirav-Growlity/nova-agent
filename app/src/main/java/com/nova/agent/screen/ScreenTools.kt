package com.nova.agent.screen

import com.nova.agent.policy.ActionTier
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolSchema
import kotlinx.coroutines.delay

/**
 * What one "do this in an app" task knows about the screen: the last element list Claude saw
 * (refs point into it) and the last screenshot (tap_point coordinates are in its pixels).
 */
class ScreenTask(val driver: ScreenDriver, val onStatus: (String) -> Unit) {
    var snapshot: ScreenSnapshot? = null
        private set
    var screenshot: Screenshot? = null
        private set

    /** Reads the screen and returns what Claude may see of it. Payment and system screens are withheld. */
    suspend fun observe(prefix: String = ""): ToolOutcome {
        val snap = driver.snapshot()
        snapshot = snap
        screenshot = null
        ScreenRequests.readRefusal(snap.packageName, snap.appLabel)?.let { why ->
            return ToolOutcome(
                "${prefix}REFUSED by the phone's safety policy: $why (${snap.appLabel ?: snap.packageName}). " +
                    "Nova must not read or use it. Stop and tell the user: \"That's a payment step, over to you.\"" +
                    if (why.contains("system")) " (For a permission or system screen say instead: \"That's a permission or system screen, over to you.\")" else "",
                isError = true,
                status = OutcomeStatus.FORBIDDEN,
            )
        }
        val hint = snap.unhelpfulReason?.let { "\nThe element list isn't useful here; call look_at_screen to see a screenshot." }.orEmpty()
        return ToolOutcome(prefix + snap.rendered + hint, untrusted = true)
    }

    suspend fun look(): ToolOutcome {
        val snap = driver.snapshot()
        snapshot = snap
        ScreenRequests.readRefusal(snap.packageName, snap.appLabel)?.let { why ->
            return ToolOutcome("REFUSED by the phone's safety policy: $why. Stop and hand over to the user.", isError = true, status = OutcomeStatus.FORBIDDEN)
        }
        val result = driver.screenshot()
        val shot = result.getOrElse { e ->
            return ToolOutcome("No screenshot: ${e.message}. Use the element list instead.\n${snap.rendered}", isError = true, untrusted = true)
        }
        screenshot = shot
        return ToolOutcome(
            "Screenshot of ${snap.appLabel ?: snap.packageName ?: "the screen"}, ${shot.width}x${shot.height} px. " +
                "tap_point takes x,y in this image's pixels. Nova's own card (\"Nova is acting\") may show at the bottom; ignore it.\n" +
                snap.rendered,
            untrusted = true,
            image = shot.jpeg,
        )
    }

    /** After an action: let the app settle, then show Claude the new screen. */
    suspend fun afterAction(what: String): ToolOutcome {
        driver.settle()
        return observe("$what Screen now:\n")
    }
}

private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))

private fun ScreenTask.target(input: ToolInput): Pair<ScreenSnapshot, FlatNode>? {
    val snap = snapshot ?: return null
    val ref = input.int("ref") ?: return null
    return snap.byRef(ref)?.let { snap to it }
}

private fun ScreenSnapshot.covering(x: Int, y: Int) = nodes.filter { it.node.bounds.contains(x, y) }

private const val STALE = "The screen changed since you read it; nothing was done."

class ReadScreenTool(private val task: ScreenTask) : NovaTool {
    override val name = "read_screen"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "List what is on screen now: numbered elements with role, text, hint, view id, what they do " +
            "(tap, edit, scroll, on/off) and bounds (left,top,right,bottom). Other tools take the [number] as ref.",
    )
    override suspend fun plan(input: ToolInput): ToolPlan = ToolPlan.Answer(task.observe())
}

class LookAtScreenTool(private val task: ScreenTask) : NovaTool {
    override val name = "look_at_screen"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Take a screenshot and look at it. Only when read_screen says the element list isn't useful " +
            "(games, Flutter apps, canvases, some web pages) or the list doesn't match what the task needs.",
    )
    override suspend fun plan(input: ToolInput): ToolPlan {
        task.onStatus("Looking at the screen")
        return ToolPlan.Answer(task.look())
    }
}

class TapTool(private val task: ScreenTask) : NovaTool {
    override val name = "tap"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Tap an element from the latest read_screen list. Taps that send, post, delete, book, confirm and " +
            "the like ask the user first; payment steps are always refused.",
        ToolSchema.integer("ref", "The element's [number] from the latest list."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val (snap, flat) = task.target(input) ?: return error("No such element. Call read_screen and use a [number] from it.")
        val request = ScreenRequests.tap(flat, snap.packageName, snap.appLabel)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Tapping \"${flat.label.ifBlank { flat.role }}\"")
            val info = task.driver.stillThere(flat) ?: return@Action task.observe("$STALE Screen now:\n")
            val ok = task.driver.click(flat, info) ||
                task.driver.tapAt(flat.node.bounds.centerX, flat.node.bounds.centerY)
            if (!ok) ToolOutcome("The tap didn't go through.", isError = true) else task.afterAction("Tapped.")
        }
    }
}

class TapPointTool(private val task: ScreenTask) : NovaTool {
    override val name = "tap_point"
    override val tier = ActionTier.SENSITIVE
    override val definition = ToolSchema.tool(
        name,
        "Tap a point in the latest look_at_screen screenshot, for things the element list doesn't show. " +
            "The user is asked to confirm every such tap, so prefer tap with a ref whenever the list has the element.",
        ToolSchema.integer("x", "Horizontal pixel in the screenshot."),
        ToolSchema.integer("y", "Vertical pixel in the screenshot."),
        ToolSchema.string("label", "What is drawn at that point, e.g. 'Start button' or 'the second video'."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val shot = task.screenshot ?: return error("Call look_at_screen first; tap_point uses its pixels.")
        val snap = task.snapshot ?: return error("Call look_at_screen first.")
        val x = input.int("x") ?: return error("x is missing")
        val y = input.int("y") ?: return error("y is missing")
        if (x !in 0 until shot.width || y !in 0 until shot.height) return error("($x, $y) is outside the ${shot.width}x${shot.height} screenshot.")
        val label = input.string("label") ?: return error("label is missing: say what is at that point")
        val (sx, sy) = shot.toScreen(x, y)
        val covering = snap.covering(sx, sy)
        val request = ScreenRequests.tapPoint(x, y, label, covering, snap.packageName, snap.appLabel)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Tapping $label")
            // The app may have moved on while the user was asked; don't tap a screen nobody saw.
            // Same app and the same elements under the point, or the tap lands on pixels nobody approved.
            val now = task.driver.snapshot()
            val same = now.packageName == snap.packageName &&
                now.covering(sx, sy).map { it.label to it.node.bounds } == covering.map { it.label to it.node.bounds }
            if (!same) return@Action task.observe("$STALE Screen now:\n")
            if (!task.driver.tapAt(sx, sy)) ToolOutcome("The tap didn't go through.", isError = true)
            else task.afterAction("Tapped at ($x, $y).")
        }
    }
}

class TypeTextTool(private val task: ScreenTask) : NovaTool {
    override val name = "type_text"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Replace the text in an editable field from the latest list. submit=true then presses the keyboard's " +
            "Enter/Search key; outside a search box that can send, so the user is asked first. Password, OTP, PIN, " +
            "card and UPI fields are always refused.",
        ToolSchema.integer("ref", "The field's [number] from the latest list."),
        ToolSchema.string("text", "Exactly the text to put in the field."),
        ToolSchema.boolean("submit", "Press Enter/Search after typing."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val (snap, field) = task.target(input) ?: return error("No such element. Call read_screen and use a [number] from it.")
        if (!field.node.editable) return error("[${field.ref}] isn't a text field. Tap it first if it opens one, then read_screen.")
        val text = input.string("text") ?: return error("text is empty")
        val submit = input.boolean("submit") ?: false
        val request = ScreenRequests.type(field, text, submit, snap.packageName, snap.appLabel)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Typing")
            val info = task.driver.stillThere(field) ?: return@Action task.observe("$STALE Screen now:\n")
            if (!task.driver.setText(info, text)) return@Action ToolOutcome("The field didn't accept the text.", isError = true)
            if (submit) {
                delay(150)
                if (!task.driver.pressEnter(info)) return@Action task.afterAction("Typed, but the field has no Enter action; tap the search or send button instead.")
            }
            task.afterAction(if (submit) "Typed and pressed Enter." else "Typed.")
        }
    }
}

class ScrollTool(private val task: ScreenTask) : NovaTool {
    override val name = "scroll"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Scroll a list to see more. 'down' shows what is further down the list.",
        ToolSchema.integer("ref", "A scrollable element's [number], or 0 for the main list on screen."),
        ToolSchema.enum("direction", "Which way to move through the content.", listOf("up", "down", "left", "right")),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val snap = task.snapshot ?: return error("Call read_screen first.")
        val direction = input.string("direction")?.lowercase() ?: "down"
        val ref = input.int("ref") ?: 0
        val list = if (ref > 0) snap.byRef(ref) ?: return error("No element [$ref].")
        else snap.nodes.filter { it.node.scrollable }.maxByOrNull { it.node.bounds.area }
        val request = ScreenRequests.navigate("scroll $direction", list?.node?.packageName ?: snap.packageName, snap.appLabel)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Scrolling $direction")
            val info = list?.let { task.driver.stillThere(it) ?: return@Action task.observe("$STALE Screen now:\n") }
            val ok = task.driver.scroll(info, direction) || task.driver.swipe(list?.node?.bounds, direction)
            if (!ok) ToolOutcome("Couldn't scroll.", isError = true) else task.afterAction("Scrolled $direction.")
        }
    }
}

class BackTool(private val task: ScreenTask) : NovaTool {
    override val name = "back"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(name, "Press Back: close a menu, the keyboard or a dialog, or go to the previous screen.")

    override suspend fun plan(input: ToolInput): ToolPlan {
        val snap = task.snapshot
        val request = ScreenRequests.navigate("go back", snap?.packageName, snap?.appLabel, answersDialogs = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Going back")
            if (!task.driver.back()) ToolOutcome("Back didn't work.", isError = true) else task.afterAction("Pressed Back.")
        }
    }
}

class WaitForTool(private val task: ScreenTask) : NovaTool {
    override val name = "wait_for"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Wait until some text appears on screen (a page loading, a search finishing), up to a few seconds, then list the screen.",
        ToolSchema.string("text", "Text to wait for (case doesn't matter)."),
        ToolSchema.integer("seconds", "How long to wait at most, 1 to 10."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val wanted = input.string("text")?.lowercase() ?: return error("text is empty")
        val seconds = (input.int("seconds") ?: 5).coerceIn(1, MAX_WAIT_S)
        task.onStatus("Waiting for \"$wanted\"")
        val deadline = System.currentTimeMillis() + seconds * 1000L
        while (true) {
            val snap = task.driver.snapshot()
            val found = snap.nodes.any { it.label.lowercase().contains(wanted) || it.node.hint?.lowercase()?.contains(wanted) == true }
            if (found) return ToolPlan.Answer(task.observe("\"$wanted\" is on screen.\n"))
            if (System.currentTimeMillis() >= deadline) return ToolPlan.Answer(task.observe("\"$wanted\" didn't appear within $seconds s. Screen now:\n"))
            delay(POLL_MS)
        }
    }

    private companion object {
        const val MAX_WAIT_S = 10
        const val POLL_MS = 400L
    }
}
