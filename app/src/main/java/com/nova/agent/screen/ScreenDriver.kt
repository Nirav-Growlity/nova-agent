package com.nova.agent.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import com.nova.agent.apps.InstalledApps
import com.nova.agent.service.NovaAccessibilityService
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine

/** A picture of the app's window sized for Claude. [frame] maps its pixels to the screen's. */
class Screenshot(
    val image: ByteArray, val width: Int, val height: Int, val frame: Frame, val looks: Looks,
    /** The text on it, in screen pixels, when that was asked for. */
    val words: List<SeenText> = emptyList(),
) {
    fun toScreen(x: Int, y: Int): Pair<Int, Int> = frame.toScreen(x, y)
}

/** The text box that has the cursor, as the keyboard sees it: works for boxes the element list doesn't have. */
data class CursorBox(
    val packageName: String?,
    val fieldId: Int,
    val fieldName: String?,
    val hint: String?,
    val label: String?,
    val password: Boolean,
    val multiLine: Boolean,
    /** What the keyboard's Enter key does there (EditorInfo.IME_ACTION_…). */
    val enterAction: Int,
) {
    val enterSearches: Boolean get() = enterAction == EditorInfo.IME_ACTION_SEARCH
    val enterSends: Boolean get() = enterAction == EditorInfo.IME_ACTION_SEND
    /** To the next box: nothing is sent. */
    val enterMovesOn: Boolean get() = enterAction == EditorInfo.IME_ACTION_NEXT || enterAction == EditorInfo.IME_ACTION_PREVIOUS
    /** The app says what Enter does. */
    val enterIsClear: Boolean get() = enterSearches || enterSends || enterMovesOn
}

/**
 * The Android half of the screen tools: reads the window tree into [ScreenNode]s, runs node
 * actions, takes screenshots and injects the odd gesture. It makes no decisions; ScreenTools
 * (through ActionPolicy) decide what it may do.
 */
class ScreenDriver(
    private val service: NovaAccessibilityService,
    private val apps: InstalledApps,
) {
    private val ownPackage = service.packageName

    /**
     * The app window the user sees (never Nova's overlay), as a flattened snapshot. Walking the
     * tree is hundreds of IPC calls, so it runs off the main thread: the overlay and key events
     * must stay responsive for the hard stop.
     */
    suspend fun snapshot(): ScreenSnapshot = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        var best = readSnapshot()
        // While a page loads, Android can't hand over some elements yet. Not for a page that takes long to read.
        for (again in 1..REREADS) {
            if (best.gaps.missing == 0 || System.currentTimeMillis() - start > REREAD_WITHIN_MS) break
            delay(REREAD_MS)
            val next = readSnapshot()
            if (next.gaps.missing <= best.gaps.missing) best = next
        }
        best
    }

    private fun readSnapshot(): ScreenSnapshot {
        // Apps don't announce every change (React Native, Compose), so Android's saved copy can be old.
        service.clearCache()
        val m = service.resources.displayMetrics
        val target = targetWindow()
        val b = target?.bounds?.takeUnless { it.isEmpty } ?: Bounds(0, 0, m.widthPixels, m.heightPixels)
        val walk = TreeWalk(Rect(b.left, b.top, b.right, b.bottom))
        val tree = target?.root?.let { convert(it, depth = 0, walk) }
        val pkg = tree?.packageName ?: target?.root?.packageName?.toString()
        return ScreenFlattener.flatten(
            tree, pkg, pkg?.let(::appLabel), m.widthPixels, m.heightPixels,
            frame = Frame(b.left, b.top, (MAX_SHOT_EDGE.toFloat() / max(b.width, b.height)).coerceAtMost(1f)),
            gaps = ReadGaps(walk.missing, walk.cut), windowId = target?.id ?: -1,
        ).copy(above = target?.above.orEmpty())
    }

    /** The app on screen right now, without reading its elements. */
    suspend fun currentPackage(): String? = withContext(Dispatchers.Default) { targetWindow()?.root?.packageName?.toString() }

    fun appLabel(packageName: String): String? = apps.label(packageName)

    /**
     * The window the user is working in. With Nova's overlay on top, rootInActiveWindow is
     * unreliable, so the window list is walked: the active or focused app window, else an active
     * system window (the notification shade pulled down, which the read gate then refuses), else
     * the topmost app window. The status and navigation bars are system windows that sit above
     * every app, so they are never picked just for being on top.
     */
    private fun targetWindow(): TargetWindow? {
        val windows = runCatching { service.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        fun ofType(type: Int) = windows.filter { it.type == type }
            .mapNotNull { w -> w.root?.let { w to it } }
            .filter { (_, root) -> root.packageName?.toString() != ownPackage }
        val apps = ofType(AccessibilityWindowInfo.TYPE_APPLICATION)
        val system = ofType(AccessibilityWindowInfo.TYPE_SYSTEM)
        val engaged: (Pair<AccessibilityWindowInfo, AccessibilityNodeInfo>) -> Boolean = { (w, _) -> w.isActive || w.isFocused }
        // What is in front doesn't answer (busy) or may not be seen (Android's permission questions):
        // then there is nothing to work with, and certainly not the app behind it.
        val front = windows.firstOrNull { (it.isActive || it.isFocused) && (it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM) }
        if (front != null && front.root == null) return null
        (apps.firstOrNull(engaged) ?: system.firstOrNull(engaged) ?: apps.firstOrNull())?.let { (w, root) ->
            return TargetWindow(w.id, root, boundsOf(w), windows.takeWhile { it.id != w.id }.associate { it.id to boundsOf(it) })
        }
        return service.rootInActiveWindow?.takeIf { it.packageName?.toString() != ownPackage }?.let { root ->
            val r = Rect().also(root::getBoundsInScreen)
            TargetWindow(root.windowId, root, Bounds(r.left, r.top, r.right, r.bottom))
        }
    }

    private class TargetWindow(val id: Int, val root: AccessibilityNodeInfo, val bounds: Bounds, val above: Map<Int, Bounds> = emptyMap())

    private fun boundsOf(window: AccessibilityWindowInfo): Bounds = Rect().also(window::getBoundsInScreen).let { Bounds(it.left, it.top, it.right, it.bottom) }

    /** What a touch at this spot would hit instead of the app in [snap], or null: the app is still on top there. */
    suspend fun coveredBy(snap: ScreenSnapshot, x: Int, y: Int): Cover? = withContext(Dispatchers.Default) {
        if (snap.windowId < 0) return@withContext null
        service.clearCache()
        val windows = runCatching { service.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        if (windows.none { it.id == snap.windowId }) return@withContext Cover.NEW_WINDOW
        val over = windows.takeWhile { it.id != snap.windowId }
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && boundsOf(it).contains(x, y) }
        when {
            // A "keyboard" as tall as the screen is only the empty window around a closed one.
            over.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && boundsOf(it).height < snap.screenHeight * 3 / 4 } -> Cover.KEYBOARD
            // Edge panels and the like are always there and let touches through; only news counts.
            over.any { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD && snap.above[it.id]?.contains(x, y) != true } -> Cover.NEW_WINDOW
            else -> null
        }
    }

    enum class Cover { KEYBOARD, NEW_WINDOW }

    /**
     * What one reading may still take, and what it missed. Hidden elements have their own share, so
     * pages kept alive behind this one, or the rest of a long web page, can't use up the visible ones'.
     */
    private class TreeWalk(val window: Rect) {
        private val start = System.currentTimeMillis()
        private val took get() = System.currentTimeMillis() - start
        var visible = 0
        var hidden = 0
        var missing = 0
        var cut = false
        val full get() = visible >= MAX_TREE_NODES || took > MAX_WALK_MS
        val fullOfHidden get() = hidden >= MAX_HIDDEN_NODES || took > MAX_HIDDEN_MS
    }

    private fun convert(info: AccessibilityNodeInfo, depth: Int, walk: TreeWalk): ScreenNode {
        val rect = Rect().also(info::getBoundsInScreen)
        val shown = info.isVisibleToUser && !rect.isEmpty
        if (shown) walk.visible++ else walk.hidden++
        val scrolledAway = !shown && !rect.isEmpty && !Rect.intersects(rect, walk.window)
        // Also into hidden and empty containers: apps draw visible things in them (a header in a
        // wrapper without a size), and each element says for itself whether it shows.
        val children = buildList {
            val count = info.childCount
            if (count > 0 && (depth >= MAX_DEPTH || scrolledAway || (!shown && walk.fullOfHidden))) {
                if (shown || rect.isEmpty) walk.cut = true
                return@buildList
            }
            for (i in 0 until count) {
                if (walk.full) { walk.cut = true; break }
                val child = runCatching { info.getChild(i) }.getOrNull()
                if (child == null) { if (shown) walk.missing++; continue }
                add(convert(child, depth + 1, walk))
            }
        }
        return describe(info, rect, children)
    }

    private fun describe(info: AccessibilityNodeInfo, rect: Rect, children: List<ScreenNode>) = ScreenNode(
        className = info.className?.toString(),
        text = info.text?.toString(),
        contentDesc = info.contentDescription?.toString(),
        hint = info.hintText?.toString(),
        viewId = info.viewIdResourceName,
        packageName = info.packageName?.toString(),
        clickable = info.isClickable,
        longClickable = info.isLongClickable,
        editable = info.isEditable,
        scrollable = info.isScrollable,
        checkable = info.isCheckable,
        checked = info.isChecked,
        password = info.isPassword || isPasswordInput(info.inputType),
        enabled = info.isEnabled,
        selected = info.isSelected,
        visible = info.isVisibleToUser,
        bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom),
        labeledBy = runCatching { info.labeledBy?.let { it.text ?: it.contentDescription }?.toString() }.getOrNull(),
        children = children,
        handle = info,
    )

    /**
     * Re-reads [flat]'s node just before acting. Null if it is gone or no longer says the same
     * thing in the same place: the user may have waited on a confirmation while the app moved on,
     * and the action must land on exactly what the policy and the user approved.
     */
    fun stillThere(flat: FlatNode): AccessibilityNodeInfo? {
        val info = flat.node.handle as? AccessibilityNodeInfo ?: return null
        if (!info.refresh()) return null
        val rect = Rect().also(info::getBoundsInScreen)
        val fresh = describe(info, rect, emptyList())
        val before = flat.node
        val same = fresh.text == before.text && fresh.contentDesc == before.contentDesc && fresh.viewId == before.viewId &&
            fresh.bounds == before.bounds && fresh.packageName == before.packageName && fresh.password == before.password
        return info.takeIf { same && fresh.visible == before.visible }
    }

    fun click(flat: FlatNode, info: AccessibilityNodeInfo): Boolean {
        val target = (flat.clickTarget?.handle as? AccessibilityNodeInfo)?.takeIf { flat.clickTarget !== flat.node } ?: info
        if (target.isCheckable || target.isClickable) {
            if (clicked(target)) return true
            if (target === info) return false
        }
        return clicked(info)
    }

    /** A busy app doesn't answer in time but still gets the click: a second one would add the thing twice. */
    private fun clicked(node: AccessibilityNodeInfo): Boolean {
        val start = SystemClock.uptimeMillis()
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK) || SystemClock.uptimeMillis() - start > NO_ANSWER_MS
    }

    /**
     * Puts [text] in the box and reads it back. Like from a keyboard first: some apps only react
     * to that (a "To" box that turns a number into a person, suggestions). Else straight into the element.
     */
    suspend fun setText(info: AccessibilityNodeInfo, text: String): Boolean {
        val line = if (info.isMultiLine) text else text.replace(newlines, " ")
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        info.refresh()
        // The cursor must really be in this box, or the text would land in another one.
        val box = focusBox(info)
        if (box != null && typeAtCursor(line, box)) return true
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, line) }
        val accepted = info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        delay(READ_BACK_MS)
        return accepted && !(info.refresh() && TypedText.differs(line, info.text?.toString()))
    }

    /** Puts the cursor in a listed box, to learn from the keyboard what its Enter key does. Null when it won't take it. */
    suspend fun focus(node: FlatNode): CursorBox? {
        val info = stillThere(node) ?: return null
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        info.refresh()
        return focusBox(info)
    }

    /** Taps the box so it gets the cursor. Null when it didn't, or when the cursor is somewhere else. */
    private suspend fun focusBox(info: AccessibilityNodeInfo): CursorBox? {
        if (!info.isFocused) info.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        repeat(FOCUS_POLLS) {
            delay(POLL_MS)
            if (info.refresh() && info.isFocused) cursorBox()?.let { box ->
                return box.takeIf { it.packageName == info.packageName?.toString() && !it.password }
            }
        }
        return null
    }

    suspend fun cursorBox(): CursorBox? = withContext(Dispatchers.Main) {
        val ime = service.inputMethod?.takeIf { it.currentInputStarted } ?: return@withContext null
        val editor = ime.currentInputEditorInfo ?: return@withContext null
        if (editor.inputType == InputType.TYPE_NULL || ime.currentInputConnection == null) return@withContext null
        CursorBox(
            packageName = editor.packageName, fieldId = editor.fieldId, fieldName = editor.fieldName,
            hint = editor.hintText?.toString(), label = editor.label?.toString(), password = isPasswordInput(editor.inputType),
            multiLine = editor.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
                editor.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0,
            enterAction = if (editor.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) EditorInfo.IME_ACTION_NONE
            else editor.imeOptions and EditorInfo.IME_MASK_ACTION,
        )
    }

    /** Replaces what is in the box with the cursor, if it is still [box] (the one the policy judged). */
    suspend fun typeAtCursor(text: String, box: CursorBox): Boolean {
        if (cursorBox() != box) return false
        val input = withContext(Dispatchers.Main) { service.inputMethod?.currentInputConnection } ?: return false
        val line = if (box.multiLine) text else text.replace(newlines, " ")
        return withContext(Dispatchers.Default) {
            input.performContextMenuAction(android.R.id.selectAll)
            input.commitText(line, 1, null)
            delay(READ_BACK_MS)
            !TypedText.differs(line, input.getSurroundingText(MAX_READ_BACK, MAX_READ_BACK, 0)?.text?.toString())
        }
    }

    /** The keyboard's Enter/Search key, in the box with the cursor when it is [box], else through the element. */
    suspend fun pressEnter(info: AccessibilityNodeInfo?, box: CursorBox?): Boolean {
        val input = box?.takeIf { it == cursorBox() }?.let { withContext(Dispatchers.Main) { service.inputMethod?.currentInputConnection } }
        if (input != null) {
            if (box.enterAction > EditorInfo.IME_ACTION_NONE) input.performEditorAction(box.enterAction)
            else for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) input.sendKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))
            return true
        }
        return info?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true
    }

    /** The cursor's box when it is this element. */
    suspend fun cursorIn(info: AccessibilityNodeInfo): CursorBox? =
        if (info.refresh() && info.isFocused) cursorBox()?.takeIf { it.packageName == info.packageName?.toString() } else null

    fun scroll(info: AccessibilityNodeInfo?, direction: String): Boolean {
        if (info != null) {
            val directional = when (direction) {
                "up" -> AccessibilityAction.ACTION_SCROLL_UP
                "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
                "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
                else -> AccessibilityAction.ACTION_SCROLL_RIGHT
            }
            if (info.actionList.any { it.id == directional.id } && info.performAction(directional.id)) return true
            val generic = if (direction == "up" || direction == "left") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (info.performAction(generic)) return true
        }
        return false
    }

    fun back(): Boolean = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)

    /** A swipe through the middle of [bounds] (or the screen), for lists without scroll actions. */
    suspend fun swipe(snap: ScreenSnapshot, bounds: Bounds?, direction: String): Boolean {
        val m = service.resources.displayMetrics
        val b = bounds ?: Bounds(0, 0, m.widthPixels, m.heightPixels)
        val (x1, y1, x2, y2) = when (direction) {
            "down" -> listOf(b.centerX, b.top + b.height * 3 / 4, b.centerX, b.top + b.height / 4)
            "up" -> listOf(b.centerX, b.top + b.height / 4, b.centerX, b.top + b.height * 3 / 4)
            "right" -> listOf(b.left + b.width * 3 / 4, b.centerY, b.left + b.width / 4, b.centerY)
            else -> listOf(b.left + b.width / 4, b.centerY, b.left + b.width * 3 / 4, b.centerY)
        }
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return gesture(snap, path, x1, y1, SWIPE_MS)
    }

    suspend fun tapAt(snap: ScreenSnapshot, x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(snap, path, x, y, TAP_MS)
    }

    /**
     * Injected input lands on the overlay too, so it is let through for the gesture's length. It
     * goes to whatever is on top at that spot, so nothing may have come up there since [snap].
     */
    private suspend fun gesture(snap: ScreenSnapshot, path: Path, x: Int, y: Int, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val run: suspend () -> Boolean = {
            if (coveredBy(snap, x, y) != null) false
            else suspendCancellableCoroutine { cont ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }
                if (!service.dispatchGesture(gesture, callback, null)) cont.resume(false)
            }
        }
        return service.overlay?.inject(x, y, run) ?: run()
    }

    /** Waits until the app stops changing (no accessibility events for a moment), up to a cap. False: it was still changing. */
    suspend fun settle(minMs: Long = SETTLE_MIN_MS, quietMs: Long = SETTLE_QUIET_MS, maxMs: Long = SETTLE_MAX_MS): Boolean {
        val start = System.currentTimeMillis()
        delay(minMs)
        while (System.currentTimeMillis() - start < maxMs) {
            if (System.currentTimeMillis() - service.lastEventAt >= quietMs) return true
            delay(POLL_MS)
        }
        return false
    }

    /**
     * A picture of the window [snap] was read from, and of nothing else: a pop-up from another app
     * (a one-time code) must not get into it. Scaled so the long side is at most [MAX_SHOT_EDGE] px.
     * Fails when Android or the app refuses, or when another window has come up since. [withWords]
     * also reads the text on it, on the phone, for screens whose element list has holes.
     */
    suspend fun screenshot(snap: ScreenSnapshot, withWords: Boolean = false): Result<Screenshot> = windowPicture(snap).mapCatching { full ->
        check(currentPackage() == snap.packageName) { "another screen came up" }
        // Only a help for Claude, who has the picture: not worth waiting long for.
        val words = if (withWords) withTimeoutOrNull(MAX_READING_MS) { ScreenReader.read(full).getOrNull() }.orEmpty() else emptyList()
        withContext(Dispatchers.Default) {
            check(!isBlank(full)) { "the app blocks screenshots" }
            val w = (full.width * snap.frame.scale).roundToInt().coerceAtLeast(1)
            val h = (full.height * snap.frame.scale).roundToInt().coerceAtLeast(1)
            val scaled = if (w != full.width) Bitmap.createScaledBitmap(full, w, h, true) else full
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, WEBP_QUALITY, out)
            val pixels = IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
            val (left, top) = snap.frame.left to snap.frame.top
            Screenshot(
                out.toByteArray(), w, h, snap.frame, Looks.of(pixels, w, h),
                words.map { s -> s.copy(bounds = s.bounds.run { Bounds(this.left + left, this.top + top, right + left, bottom + top) }) },
            )
        }
    }

    private suspend fun windowPicture(snap: ScreenSnapshot): Result<Bitmap> {
        if (snap.windowId < 0) return Result.failure(IllegalStateException("no window to take a picture of"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return retryTooSoon { takeShot { callback -> service.takeScreenshotOfWindow(snap.windowId, service.mainExecutor, callback) } }
        }
        // Android 13 can only take the whole display: not when any other app's window is over this one.
        val m = service.resources.displayMetrics
        val others = runCatching { service.windows }.getOrDefault(emptyList()).any { w ->
            w.id != snap.windowId && w.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }
        if (others) return Result.failure(IllegalStateException("another window is over the app"))
        return capture().mapCatching { full ->
            val w = (m.widthPixels - snap.frame.left).coerceAtMost(full.width - snap.frame.left)
            val h = (m.heightPixels - snap.frame.top).coerceAtMost(full.height - snap.frame.top)
            if (snap.frame.left == 0 && snap.frame.top == 0) full else Bitmap.createBitmap(full, snap.frame.left, snap.frame.top, w, h)
        }
    }

    /** Protected screens come out black instead of failing. The top and bottom (status bar, buttons) don't count. */
    private fun isBlank(b: Bitmap): Boolean {
        val first = b.getPixel(b.width / 2, b.height / 2)
        for (i in 1..BLANK_GRID) for (j in 1..BLANK_GRID) {
            if (b.getPixel(b.width * i / (BLANK_GRID + 1), b.height / 8 + b.height * 3 / 4 * j / (BLANK_GRID + 1)) != first) return false
        }
        return (first and 0xFFFFFF) == 0
    }

    /** The words visible around a point right now, on whatever window is on top there. */
    suspend fun wordsAround(x: Int, y: Int): Result<PointWords> = wordsNow().map { PointWords.around(x, y, it) }

    /** The words drawn on a control right now, without the [other] controls inside it. */
    suspend fun wordsIn(bounds: Bounds, other: List<Bounds>): Result<PointWords> = wordsNow().map { PointWords.within(bounds, it, other) }

    private suspend fun wordsNow(): Result<List<SeenText>> = capture().mapCatching { full ->
        val words = withTimeoutOrNull(MAX_POINT_READING_MS) { ScreenReader.read(full).getOrThrow() } ?: error("reading the screen took too long")
        // A protected screen is black: no words then doesn't mean an empty spot.
        val inTheMiddle = words.any { it.bounds.centerY in full.height / 8..full.height * 7 / 8 }
        check(inTheMiddle || !isBlank(full)) { "the app blocks screenshots" }
        words
    }

    /** The display without Nova's own card on it, which would hide (and be read as) part of the app. */
    private suspend fun capture(): Result<Bitmap> {
        val shoot: suspend () -> Result<Bitmap> = {
            retryTooSoon { takeShot { callback -> service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback) } }
        }
        return service.overlay?.unseen(shoot) ?: shoot()
    }

    private suspend fun retryTooSoon(shoot: suspend () -> Result<Bitmap>): Result<Bitmap> {
        val first = shoot()
        if (first.exceptionOrNull() !is TooSoon) return first
        delay(SHOT_INTERVAL_MS)
        return shoot()
    }

    private class TooSoon : IllegalStateException("screenshots were taken too quickly; try again")

    private suspend fun takeShot(shoot: (AccessibilityService.TakeScreenshotCallback) -> Unit): Result<Bitmap> = suspendCancellableCoroutine { cont ->
        shoot(
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val shot = runCatching {
                        result.hardwareBuffer.use { buffer ->
                            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: error("no bitmap")
                            hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() } ?: error("no bitmap")
                        }
                    }
                    if (cont.isActive) cont.resume(shot)
                }

                override fun onFailure(errorCode: Int) {
                    val why = when (errorCode) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> IllegalStateException("the app blocks screenshots (secure window)")
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> TooSoon()
                        else -> IllegalStateException("Android refused the screenshot (error $errorCode)")
                    }
                    if (cont.isActive) cont.resume(Result.failure(why))
                }
            },
        )
    }

    private fun isPasswordInput(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    companion object {
        private const val MAX_TREE_NODES = 1_500
        private const val MAX_HIDDEN_NODES = 1_000
        private const val MAX_WALK_MS = 3_000L
        private const val MAX_HIDDEN_MS = 600L
        private const val MAX_DEPTH = 100
        private const val REREADS = 2
        private const val REREAD_MS = 150L
        private const val REREAD_WITHIN_MS = 800L
        /** Android allows about three screenshots a second. */
        private const val SHOT_INTERVAL_MS = 400L
        /** A phone screen then costs Claude about 700 tokens (one per 28x28 pixels). */
        const val MAX_SHOT_EDGE = 1_092
        private const val WEBP_QUALITY = 55
        private const val MAX_READING_MS = 2_000L
        private const val MAX_POINT_READING_MS = 12_000L
        private const val BLANK_GRID = 24
        /** Android gives up waiting for an app's answer to a click after 5 s. */
        private const val NO_ANSWER_MS = 2_000L
        private const val READ_BACK_MS = 150L
        private const val MAX_READ_BACK = 2_000
        private const val FOCUS_POLLS = 20
        private val newlines = Regex("[\\r\\n]+")
        private const val TAP_MS = 60L
        private const val SWIPE_MS = 350L
        private const val SETTLE_MIN_MS = 350L
        private const val SETTLE_QUIET_MS = 300L
        private const val SETTLE_MAX_MS = 2_000L
        private const val POLL_MS = 50L
    }
}
