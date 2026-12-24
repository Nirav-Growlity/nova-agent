package com.nova.agent.screen

import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PaymentDenylist
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolSchema
import kotlinx.coroutines.delay

/**
 * What one "do this in an app" task knows about the screen: the last element list Claude saw
 * (refs point into it) and the last picture. Positions in both are in the picture's pixels.
 */
class ScreenTask(
    val driver: ScreenDriver,
    /** Null when Claude may see this app's screen, else what to tell it instead (see ScreenAgent). */
    private val mayRead: suspend (packageName: String?, appLabel: String?) -> ToolOutcome? = { _, _ -> null },
    val onStatus: (String) -> Unit,
) {
    var snapshot: ScreenSnapshot? = null
        private set
    var picture: Screenshot? = null
        private set

    /** Actions that changed nothing since the screen last changed: doing one again is no use. */
    private val deadEnds = mutableSetOf<String>()

    /** One look at the screen. [refusal]: Claude may not see it, and gets this instead. */
    private class Reading(val snap: ScreenSnapshot, val picture: Screenshot?, val noPicture: String?, val refusal: ToolOutcome? = null)

    private suspend fun read(): Reading {
        val now = readOnce()
        // Something opened between the list and the picture: look once more, so they match.
        return if (now.refusal == null && now.picture == null && driver.currentPackage() != now.snap.packageName) readOnce() else now
    }

    /** Reads the page an action or an app start leads to, once there is something on it: pages come in after their window. */
    private suspend fun readLoaded(): Reading {
        var now = read()
        val deadline = System.currentTimeMillis() + LOADING_MS
        while (now.refusal == null && stillLoading(now.snap) && System.currentTimeMillis() < deadline) {
            delay(BUSY_POLL_MS)
            if (!stillLoading(driver.snapshot())) now = read()
        }
        return now
    }

    private fun stillLoading(snap: ScreenSnapshot) = snap.nodes.isEmpty() || (snap.gaps.missing > 0 && snap.nodes.size < HARDLY_ANY)

    private var blind = 0

    private suspend fun readOnce(): Reading {
        var snap = driver.snapshot()
        // An app that is starting or busy doesn't answer at all for a while.
        val deadline = System.currentTimeMillis() + BUSY_APP_MS
        while (snap.packageName == null && System.currentTimeMillis() < deadline) {
            delay(BUSY_POLL_MS)
            snap = driver.snapshot()
        }
        blind = if (snap.packageName == null) blind + 1 else 0
        if (blind >= MAX_BLIND) return Reading(snap, null, null, ToolOutcome(
            "Not done: nothing on this screen can be read. Most likely Android is asking the user for a permission, which Nova can't see or answer. " +
                "Stop, and tell the user exactly: \"$BLIND_MESSAGE\"",
            isError = true,
        ))
        refusal(snap)?.let { return Reading(snap, null, null, it) }
        // The box itself is only dots, but its label and the page around it stay out of pictures too.
        if (snap.hasPassword) return Reading(snap, null, "a password box is showing")
        val shot = driver.screenshot(snap, withWords = snap.gaps.any || snap.unhelpfulReason != null)
        return Reading(snap, shot.getOrNull(), shot.exceptionOrNull()?.let { it.message ?: "it failed" })
    }

    private suspend fun refusal(snap: ScreenSnapshot): ToolOutcome? {
        ScreenRequests.readRefusal(snap.packageName, snap.appLabel)?.let { why ->
            return ToolOutcome(
                "REFUSED by the phone's safety policy: $why (${snap.appLabel ?: snap.packageName}). " +
                    "Nova must not read or use it. Stop and tell the user: \"That's a payment step, over to you.\"" +
                    if (why.contains("system")) " (For a permission or system screen say instead: \"That's a permission or system screen, over to you.\")" else "",
                isError = true,
                status = OutcomeStatus.FORBIDDEN,
            )
        }
        return mayRead(snap.packageName, snap.appLabel)
    }

    /** Reads the screen and returns what Claude may see of it. Payment and system screens are withheld. */
    suspend fun observe(prefix: String = ""): ToolOutcome {
        val before = snapshot
        val beforePicture = picture
        val now = if (before == null) readLoaded() else read()
        if (before == null || changed(before, beforePicture, now) != false) deadEnds.clear()
        return show(now, prefix)
    }

    /** What Claude was told instead of a screen it may not see. */
    private var withheld: ToolOutcome? = null

    /** The latest list and picture again, without a new look (a long task starting over). */
    fun current(): ToolOutcome {
        val snap = snapshot ?: return withheld ?: ToolOutcome("(nothing read yet; use read_screen)")
        return ToolOutcome(describe(snap, picture, null), untrusted = true, image = picture?.image)
    }

    private fun show(now: Reading, prefix: String): ToolOutcome {
        now.refusal?.let {
            // Not kept, so that a task starting over can't show it after all.
            snapshot = null
            picture = null
            withheld = it
            return it.copy(text = prefix.replace('\n', ' ') + it.text)
        }
        snapshot = now.snap
        picture = now.picture
        return ToolOutcome(prefix + describe(now.snap, now.picture, now.noPicture), untrusted = true, image = now.picture?.image)
    }

    private fun describe(snap: ScreenSnapshot, picture: Screenshot?, noPicture: String?): String = buildString {
        append(snap.rendered)
        picture?.let { append(SeenOnly.render(snap, it.words)) }
        noPicture?.let { append("\n(no picture: ").append(it).append(')') }
    }

    /** Null when that can't be told (no picture to compare). */
    private fun changed(before: ScreenSnapshot, beforePicture: Screenshot?, now: Reading): Boolean? = when {
        now.refusal != null || before.rendered != now.snap.rendered || before.packageName != now.snap.packageName -> true
        beforePicture == null || now.picture == null -> null
        else -> beforePicture.looks.differsFrom(now.picture.looks)
    }

    /**
     * After an action: let the app settle, look, and say whether it did anything. An unchanged
     * screen isn't sent again: Claude still has it.
     *
     * @param key what was done, to stop it from being repeated for nothing.
     * @param final it sent, posted or booked something with the user's yes: never invite a second try.
     */
    suspend fun afterAction(what: String, key: String? = null, final: Boolean = false, nothing: String = TRY_OTHERWISE): ToolOutcome {
        val before = snapshot
        val beforePicture = picture
        val quiet = driver.settle()
        // A game or a drawn page has no elements at all: nothing to wait for there.
        var now = if (before == null || before.nodes.size >= HARDLY_ANY) readLoaded() else read()
        var changed = if (before == null) true else changed(before, beforePicture, now)
        if (changed != true) { // a slow app or network
            delay(SECOND_LOOK_MS)
            now = read()
            changed = if (before == null) true else changed(before, beforePicture, now)
        }
        if (changed == true) {
            deadEnds.clear()
            val loading = if (!quiet && now.snap.nodes.size < FEW_ELEMENTS) " It may still be loading." else ""
            // Only the picture changed (a tick, a colour): the list Claude has is still right.
            if (before != null && now.refusal == null && now.picture != null && before.rendered == now.snap.rendered) {
                snapshot = now.snap
                picture = now.picture
                return ToolOutcome("$what$loading The list is the same as before and its numbers still work. See in the new picture whether it did what you wanted:", untrusted = true, image = now.picture.image)
            }
            return show(now, "$what$loading Screen now:\n")
        }
        snapshot = now.snap // same list, fresh elements
        if (now.picture != null) picture = now.picture
        if (final) return ToolOutcome("$what The screen looks the same, but it may well have gone through. Don't do it again; check where it would show.")
        if (changed == null) return ToolOutcome("$what The list is the same as before, and there is no picture of this screen to tell whether something changed. Check before doing it again.")
        key?.let { deadEnds += it }
        return ToolOutcome("$what But nothing changed on the screen; the list and picture you have are still right. $nothing")
    }

    /** For the start of a tool: the same thing already did nothing here. */
    fun triedInVain(key: String): Boolean = key in deadEnds

    fun startOver() = deadEnds.clear()

    /** The row or card the element is part of, for the task's own notes. */
    fun rowOf(ref: Int): String? = snapshot?.let { s -> s.byRef(ref)?.inside?.let(s::byRef)?.label }

    private companion object {
        const val SECOND_LOOK_MS = 700L
        const val FEW_ELEMENTS = 12
        const val HARDLY_ANY = 3
        /** Looks in a row that found nothing at all. */
        const val MAX_BLIND = 2
        const val BLIND_MESSAGE = "I can't see this app right now. It may be waiting for you to allow something, so please look at your phone."
        const val LOADING_MS = 4_000L
        const val BUSY_APP_MS = 8_000L
        const val BUSY_POLL_MS = 400L
        const val TRY_OTHERWISE = "Try it another way: the element inside or around it, or tap_point on it in the picture."
    }
}

/** Text that is on the picture but not in the element list, for apps that tell accessibility little or nothing. */
object SeenOnly {
    private const val MAX_LINES = 40
    private const val PAGE_SHARE_PERCENT = 50

    fun render(snap: ScreenSnapshot, words: List<SeenText>): String {
        val area = snap.screenWidth.toLong() * snap.screenHeight
        val covering = snap.nodes.filter {
            it.label.isNotBlank() && it.role != "canvas" && !it.node.scrollable && (area <= 0 || it.node.bounds.area * 100 / area < PAGE_SHARE_PERCENT)
        }
        val new = words.filter { w ->
            w.text.count(Char::isLetterOrDigit) >= 2 && covering.none { it.node.bounds.contains(w.bounds.centerX, w.bounds.centerY) }
        }
        if (new.isEmpty()) return ""
        return buildString {
            append("\nOnly in the picture, no number (use tap_point):")
            for (w in new.take(MAX_LINES)) {
                append("\nseen \"").append(ScreenFlattener.clip(w.text)).append("\" @")
                    .append(snap.frame.x(w.bounds.centerX)).append(',').append(snap.frame.y(w.bounds.centerY))
            }
        }
    }
}

private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))

private fun ScreenTask.target(input: ToolInput): Pair<ScreenSnapshot, FlatNode>? {
    val snap = snapshot ?: return null
    val ref = input.int("ref") ?: return null
    return snap.byRef(ref)?.let { snap to it }
}

private fun ScreenSnapshot.covering(x: Int, y: Int) = nodes.filter { it.node.bounds.contains(x, y) }

/** Buttons of their own inside this control ("Buy now" on a product card): they aren't what it does. */
private fun ScreenSnapshot.controlsInside(flat: FlatNode): List<Bounds> = nodes.filter {
    it !== flat && it.clickTarget === it.node && flat.node.bounds.contains(it.node.bounds.centerX, it.node.bounds.centerY) &&
        it.node.bounds.area < flat.node.bounds.area / 2
}.map { it.node.bounds }

/** Something about paying is level with [y], where a sideways swipe would pass. */
private fun ScreenSnapshot.payingWordsAt(y: Int) = nodes.any { n ->
    y in n.node.bounds.top until n.node.bounds.bottom && !n.node.scrollable && ScreenRequests.tapTexts(n).any(PaymentDenylist::isPaymentUiText)
}

private const val STALE = "The screen changed since you read it; nothing was done."
private const val AGAIN = "You already did exactly that and nothing changed, so it wasn't done again. " +
    "Do something else: another element, tap_point on the picture, scroll, or wait_for if the app is loading."

class ReadScreenTool(private val task: ScreenTask) : NovaTool {
    override val name = "read_screen"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Look at the screen again: the numbered list and the picture. Every action already returns the screen after it, " +
            "so use this only when the screen may have changed by itself.",
    )
    override suspend fun plan(input: ToolInput): ToolPlan {
        task.onStatus("Looking at the screen")
        return ToolPlan.Answer(task.observe())
    }
}

class TapTool(private val task: ScreenTask) : NovaTool {
    override val name = "tap"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Tap an element from the latest list. Just do it: the phone itself asks the user when a tap would " +
            "send, post, delete or book something. Payment steps are always refused.",
        ToolSchema.integer("ref", "The element's [number] from the latest list."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val (snap, flat) = task.target(input) ?: return error("No such element in the latest list. If you can see it in the picture, use tap_point.")
        // A tap there would land in its middle, on whatever happens to be drawn at that point.
        if (flat.role == "canvas" || (flat.role == "list" && flat.clickTarget == null)) {
            return error("[${flat.ref}] is a whole area, not one thing. Tap an element inside it, or use tap_point on the picture.")
        }
        val key = "tap ${flat.label} ${flat.node.bounds}"
        if (task.triedInVain(key)) return error(AGAIN)
        val (x, y) = flat.node.bounds.centerX to flat.node.bounds.centerY
        // Nothing to click by itself: the tap is a touch on whatever is drawn there, perhaps
        // something over this element, so the words on that spot are judged too.
        val touch = flat.clickTarget == null && !flat.node.editable
        var words: Result<PointWords>? = null
        if (touch || ScreenRequests.needsReading(flat, snap.gaps.any)) {
            if (task.driver.currentPackage() != snap.packageName) return ToolPlan.Answer(task.observe("$STALE Screen now:\n"))
            words = if (touch) task.driver.wordsAround(x, y) else task.driver.wordsIn(flat.node.bounds, snap.controlsInside(flat))
            // Nobody knows what this control says, and something here is about paying.
            if (!touch && words.isFailure && (snap.gaps.any || snap.nodes.any { PaymentDenylist.isPaymentUiText(it.label) })) return error(
                "NOT DONE: [${flat.ref}] has no words, and the phone couldn't read the picture (${words.exceptionOrNull()?.message}) to check what it is. " +
                    "Use another element, or read_screen and try again."
            )
        }
        val seen = words?.getOrNull()
        val readAt = System.currentTimeMillis()
        val request = ScreenRequests.tap(flat, snap.packageName, snap.appLabel, snap.nodes, seen)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Tapping \"${flat.label.ifBlank { flat.role }}\"")
            val info = task.driver.stillThere(flat) ?: return@Action task.observe("$STALE Screen now:\n")
            val ok = task.driver.click(flat, info) || (touch && seen != null && task.stillReads(seen, x, y, readAt) && task.driver.tapAt(snap, x, y))
            if (!ok) ToolOutcome("The tap didn't go through. $TRY_THE_PICTURE", isError = true)
            else task.afterAction("Tapped.", key, final = request.irreversible == true)
        }
    }
}

/** Older than this (the user was asked), a spot is read again before the tap. */
private const val FRESH_MS = 1_500L
private const val TRY_THE_PICTURE = "Use tap_point on it in the picture, or another element."

private suspend fun ScreenTask.stillReads(seen: PointWords, x: Int, y: Int, readAt: Long): Boolean =
    System.currentTimeMillis() - readAt < FRESH_MS || driver.wordsAround(x, y).getOrNull()?.at == seen.at

class TapPointTool(private val task: ScreenTask) : NovaTool {
    override val name = "tap_point"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Tap a point in the latest picture, for things the list doesn't have or when tapping their number did nothing. " +
            "Aim for the middle of the thing. Prefer tap with a ref whenever the list has the element: it can't miss.",
        ToolSchema.integer("x", "Horizontal pixel in the picture."),
        ToolSchema.integer("y", "Vertical pixel in the picture."),
        ToolSchema.string("label", "What is drawn at that point, in English (translate the words on a button), e.g. 'Start button' or 'the second video'."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val shot = task.picture ?: return error("There is no picture of this screen, so tap_point can't aim. Use the list.")
        val snap = task.snapshot ?: return error("Call read_screen first.")
        val x = input.int("x") ?: return error("x is missing")
        val y = input.int("y") ?: return error("y is missing")
        if (x !in 0 until shot.width || y !in 0 until shot.height) return error("($x, $y) is outside the ${shot.width}x${shot.height} picture.")
        val label = input.string("label") ?: return error("label is missing: say what is at that point")
        val (sx, sy) = shot.toScreen(x, y)
        // Only words in Latin letters can be checked.
        if (!ScreenRequests.hasLatin(label)) return error("NOT DONE: give the label in English.")
        // A few pixels to the side is the same thing again.
        val key = "point ${x / SAME_SPOT} ${y / SAME_SPOT}"
        if (task.triedInVain(key)) return error(AGAIN)
        // Another app may have opened since (a payment app, say): its screen must not be read at all.
        if (task.driver.currentPackage() != snap.packageName) return ToolPlan.Answer(task.observe("$STALE Screen now:\n"))
        if (task.driver.coveredBy(snap, sx, sy) == ScreenDriver.Cover.KEYBOARD) return error(
            "NOT DONE: the keyboard lies over that spot. Press back once to close it, or scroll, and look again."
        )
        val covering = snap.covering(sx, sy)
        // The words really there now, so the policy doesn't have to take Claude's word for it.
        val words = task.driver.wordsAround(sx, sy)
        // Not something to ask the user: they can't know which spot it is either.
        val seen = words.getOrNull() ?: return error(
            "NOT DONE: the phone couldn't read that spot (${words.exceptionOrNull()?.message}), so it couldn't check it. " +
                "Call read_screen: the page may have been loading. Then use the list if it has what you need, or tap_point again."
        )
        val readAt = System.currentTimeMillis()
        val request = ScreenRequests.tapPoint(
            label, seen, covering, snap.packageName, snap.appLabel, snap.nodes,
            screenArea = snap.screenWidth.toLong() * snap.screenHeight,
        )
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Tapping $label")
            // The app may have moved on while the user was asked; don't tap a screen nobody saw.
            // Same app and the same elements under the point, or the tap lands on pixels nobody approved.
            val now = task.driver.snapshot()
            val same = now.packageName == snap.packageName &&
                now.covering(sx, sy).map { it.label to it.node.bounds } == covering.map { it.label to it.node.bounds } &&
                task.stillReads(seen, sx, sy, readAt)
            if (!same || task.driver.coveredBy(snap, sx, sy) != null) return@Action task.observe("$STALE Screen now:\n")
            if (!task.driver.tapAt(snap, sx, sy)) ToolOutcome("The tap didn't go through. Call read_screen: something may have come up.", isError = true)
            else task.afterAction("Tapped at ($x, $y).", key, final = request.irreversible == true)
        }
    }

    private companion object {
        const val SAME_SPOT = 12
    }
}

class TypeTextTool(private val task: ScreenTask) : NovaTool {
    override val name = "type_text"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(
        name,
        "Replace the text in a text box. submit=true then presses the keyboard's " +
            "Enter/Search key. Use submit only in search and destination boxes; elsewhere type with submit=false " +
            "and tap the app's own button. Password, OTP, PIN, card and UPI fields are always refused.",
        ToolSchema.integer("ref", "The field's [number] from the latest list. 0: the box that has the cursor, for a box the list doesn't have (tap it first)."),
        ToolSchema.string("text", "Exactly the text to put in the field."),
        ToolSchema.boolean("submit", "Press Enter/Search after typing."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val snap = task.snapshot ?: return error("Call read_screen first.")
        val ref = input.int("ref") ?: return error("ref is missing")
        val text = input.string("text") ?: return error("text is empty")
        val submit = input.boolean("submit") ?: false
        val listed = if (ref > 0) snap.byRef(ref) ?: return error("No such element. Use a [number] from the latest list.") else null
        // A box the list shows as a button or not at all: what has the cursor is what gets typed into.
        if (listed == null || !listed.node.editable) return atCursor(listed, snap, text, submit)

        // A box that doesn't say what it is for: with the cursor in it, the keyboard's Enter key does.
        val named = ScreenRequests.isSearchField(listed) || ScreenRequests.isRecipientField(listed)
        val known = if (submit && !named && !listed.node.password && task.driver.currentPackage() == snap.packageName) task.driver.focus(listed) else null
        val enter = submit && (named || known?.enterIsClear == true)
        val request = ScreenRequests.type(listed, text, enter, snap.packageName, snap.appLabel, snap.nodes, known)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Typing")
            val info = task.driver.stillThere(listed) ?: return@Action task.observe("$STALE Screen now:\n")
            if (!task.driver.setText(info, text)) return@Action ToolOutcome("The box didn't take the text. Tap it, then use type_text with ref 0.", isError = true)
            if (!enter) return@Action task.afterAction(if (submit) NOT_ENTERED else "Typed.", nothing = NOT_SHOWN)
            delay(ENTER_MS)
            val box = task.driver.cursorIn(info)
            // The policy took this for a search box; the keyboard says Enter sends.
            if (box?.enterSends == true && request.irreversible != true) {
                return@Action task.afterAction("Typed, but Enter would send it here, so it wasn't pressed. Tap the app's own button.")
            }
            if (!task.driver.pressEnter(info, box)) return@Action task.afterAction("Typed, but the box has no Enter action; tap the search or send button instead.")
            task.afterAction("Typed and pressed Enter.", final = request.irreversible == true, nothing = NOT_SHOWN)
        }
    }

    private suspend fun atCursor(listed: FlatNode?, snap: ScreenSnapshot, text: String, submit: Boolean): ToolPlan {
        val box = task.driver.cursorBox()
        if (box == null || box.packageName != snap.packageName) {
            return error(
                (if (listed != null) "[${listed.ref}] isn't a text box itself, and no" else "No") +
                    " text box has the cursor. Tap the box first (tap, or tap_point on the picture), then type_text with ref 0."
            )
        }
        val field = ScreenRequests.cursorField(box)
        val enter = submit && (ScreenRequests.isSearchField(field) || ScreenRequests.isRecipientField(field) || box.enterIsClear)
        val request = ScreenRequests.type(field, text, enter, snap.packageName, snap.appLabel, snap.nodes, box)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Typing")
            // Still the box the policy judged, or nothing is typed.
            if (!task.driver.typeAtCursor(text, box)) return@Action task.observe("The box didn't take the text, or the cursor moved away from it. Screen now:\n")
            if (!enter) return@Action task.afterAction(if (submit) NOT_ENTERED else "Typed.", nothing = NOT_SHOWN)
            delay(ENTER_MS)
            if (!task.driver.pressEnter(null, box)) return@Action task.afterAction("Typed, but Enter couldn't be pressed; tap the search or send button instead.")
            task.afterAction("Typed and pressed Enter.", final = request.irreversible == true, nothing = NOT_SHOWN)
        }
    }

    private companion object {
        const val ENTER_MS = 150L
        /** Better than asking the user about an Enter key nobody can explain. */
        const val NOT_ENTERED = "Typed, but Enter wasn't pressed: nothing says this is a search box, so Enter could send something. " +
            "Tap a suggestion, or the app's own search or send button."
        const val NOT_SHOWN = "If the text isn't in the box, tap the box and use type_text with ref 0."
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
        // Dragging something that isn't a list could be a "Slide to pay" bar.
        if (list != null && !list.node.scrollable) return error("[$ref] doesn't scroll. Use 0 for the main list, or an element marked scroll.")
        val sideways = direction == "left" || direction == "right"
        if (sideways && (list == null || snap.payingWordsAt(list.node.bounds.centerY))) return error("Nothing here scrolls sideways safely.")
        val request = ScreenRequests.navigate("scroll $direction", list?.node?.packageName ?: snap.packageName, snap.appLabel)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Scrolling $direction")
            val info = list?.let { task.driver.stillThere(it) ?: return@Action task.observe("$STALE Screen now:\n") }
            val ok = task.driver.scroll(info, direction) || task.driver.swipe(snap, list?.node?.bounds, direction)
            if (!ok) ToolOutcome("Couldn't scroll. If the keyboard is open, press back once to close it.", isError = true) else task.afterAction("Scrolled $direction.", nothing = "This is the end of the list in that direction.")
        }
    }
}

class BackTool(private val task: ScreenTask) : NovaTool {
    override val name = "back"
    override val tier = ActionTier.SAFE
    override val definition = ToolSchema.tool(name, "Press Back: close a menu, the keyboard or a dialog, or go to the previous screen.")

    override suspend fun plan(input: ToolInput): ToolPlan {
        // What is in front now, not at the last look: Back would answer a permission question that just came up.
        val pkg = task.driver.currentPackage() ?: return ToolPlan.Answer(task.observe("Back wasn't pressed: nothing on screen can be read. Screen now:\n"))
        val request = ScreenRequests.navigate("go back", pkg, task.driver.appLabel(pkg), answersDialogs = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            task.onStatus("Going back")
            if (!task.driver.back()) ToolOutcome("Back didn't work.", isError = true)
            else task.afterAction("Pressed Back.", nothing = "Look for a close or back button on the screen instead.")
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
        task.startOver() // what did nothing before may work once the app has loaded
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
