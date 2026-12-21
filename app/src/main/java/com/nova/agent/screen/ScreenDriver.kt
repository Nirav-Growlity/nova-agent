package com.nova.agent.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.text.InputType
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.nova.agent.apps.InstalledApps
import com.nova.agent.service.NovaAccessibilityService
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine

/** A screenshot sized for Claude, and how its pixels map to the screen's. */
class Screenshot(val jpeg: ByteArray, val width: Int, val height: Int, val scale: Float) {
    fun toScreen(x: Int, y: Int): Pair<Int, Int> = (x / scale).roundToInt() to (y / scale).roundToInt()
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
    suspend fun snapshot(): ScreenSnapshot = withContext(Dispatchers.Default) { readSnapshot() }

    private fun readSnapshot(): ScreenSnapshot {
        val metrics = service.resources.displayMetrics
        val root = targetWindowRoot()
        val tree = root?.let { convert(it, depth = 0, budget = intArrayOf(MAX_TREE_NODES)) }
        val pkg = root?.packageName?.toString()
        return ScreenFlattener.flatten(tree, pkg, pkg?.let(::appLabel), metrics.widthPixels, metrics.heightPixels)
    }

    fun appLabel(packageName: String): String? = apps.label(packageName)

    /**
     * The window the user is working in. With Nova's overlay on top, rootInActiveWindow is
     * unreliable, so the window list is walked: the active or focused app window, else an active
     * system window (the notification shade pulled down, which the read gate then refuses), else
     * the topmost app window. The status and navigation bars are system windows that sit above
     * every app, so they are never picked just for being on top.
     */
    private fun targetWindowRoot(): AccessibilityNodeInfo? {
        val windows = runCatching { service.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        fun ofType(type: Int) = windows.filter { it.type == type }
            .mapNotNull { w -> w.root?.let { w to it } }
            .filter { (_, root) -> root.packageName?.toString() != ownPackage }
        val apps = ofType(AccessibilityWindowInfo.TYPE_APPLICATION)
        val system = ofType(AccessibilityWindowInfo.TYPE_SYSTEM)
        val engaged: (Pair<AccessibilityWindowInfo, AccessibilityNodeInfo>) -> Boolean = { (w, _) -> w.isActive || w.isFocused }
        return (apps.firstOrNull(engaged) ?: system.firstOrNull(engaged) ?: apps.firstOrNull())?.second
            ?: service.rootInActiveWindow?.takeIf { it.packageName?.toString() != ownPackage }
    }

    private fun convert(info: AccessibilityNodeInfo, depth: Int, budget: IntArray): ScreenNode {
        budget[0]--
        val rect = Rect().also(info::getBoundsInScreen)
        val children = if (depth >= MAX_DEPTH) emptyList() else buildList {
            for (i in 0 until info.childCount) {
                if (budget[0] <= 0) break
                val child = runCatching { info.getChild(i) }.getOrNull() ?: continue
                add(convert(child, depth + 1, budget))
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
        return info.takeIf { same && fresh.visible }
    }

    fun click(flat: FlatNode, info: AccessibilityNodeInfo): Boolean {
        val target = (flat.clickTarget?.handle as? AccessibilityNodeInfo)?.takeIf { flat.clickTarget !== flat.node } ?: info
        if (target.isCheckable || target.isClickable) {
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return info.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun setText(info: AccessibilityNodeInfo, text: String): Boolean {
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun pressEnter(info: AccessibilityNodeInfo): Boolean =
        info.performAction(AccessibilityAction.ACTION_IME_ENTER.id)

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
    suspend fun swipe(bounds: Bounds?, direction: String): Boolean {
        val m = service.resources.displayMetrics
        val b = bounds ?: Bounds(0, 0, m.widthPixels, m.heightPixels)
        val (x1, y1, x2, y2) = when (direction) {
            "down" -> listOf(b.centerX, b.top + b.height * 3 / 4, b.centerX, b.top + b.height / 4)
            "up" -> listOf(b.centerX, b.top + b.height / 4, b.centerX, b.top + b.height * 3 / 4)
            "right" -> listOf(b.left + b.width * 3 / 4, b.centerY, b.left + b.width / 4, b.centerY)
            else -> listOf(b.left + b.width / 4, b.centerY, b.left + b.width * 3 / 4, b.centerY)
        }
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return gesture(path, SWIPE_MS)
    }

    suspend fun tapAt(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(path, TAP_MS)
    }

    /** Injected input lands on the overlay too, so it is let through for the gesture's length. */
    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val run: suspend () -> Boolean = {
            suspendCancellableCoroutine { cont ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }
                if (!service.dispatchGesture(gesture, callback, null)) cont.resume(false)
            }
        }
        return service.overlay?.passThrough(run) ?: run()
    }

    /** Waits until the app stops changing (no accessibility events for a moment), up to a cap. */
    suspend fun settle(minMs: Long = SETTLE_MIN_MS, quietMs: Long = SETTLE_QUIET_MS, maxMs: Long = SETTLE_MAX_MS) {
        val start = System.currentTimeMillis()
        delay(minMs)
        while (System.currentTimeMillis() - start < maxMs) {
            if (System.currentTimeMillis() - service.lastEventAt >= quietMs) return
            delay(POLL_MS)
        }
    }

    /**
     * A screenshot of the display, scaled so the long side is at most [MAX_SHOT_EDGE] px (about a
     * thousand image tokens), as JPEG. Null when Android refuses: a secure window (banking apps,
     * DRM video), or two screenshots too close together.
     */
    suspend fun screenshot(): Result<Screenshot> = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val shot = runCatching {
                        result.hardwareBuffer.use { buffer ->
                            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: error("no bitmap")
                            val scale = MAX_SHOT_EDGE.toFloat() / max(hw.width, hw.height)
                            val s = if (scale < 1f) scale else 1f
                            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            val scaled = if (s < 1f) Bitmap.createScaledBitmap(soft, (soft.width * s).roundToInt(), (soft.height * s).roundToInt(), true) else soft
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                            Screenshot(out.toByteArray(), scaled.width, scaled.height, s).also {
                                if (scaled !== soft) scaled.recycle()
                                soft.recycle()
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(shot)
                }

                override fun onFailure(errorCode: Int) {
                    val why = when (errorCode) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the app blocks screenshots (secure window)"
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "screenshots were taken too quickly; try again"
                        else -> "Android refused the screenshot (error $errorCode)"
                    }
                    if (cont.isActive) cont.resume(Result.failure(IllegalStateException(why)))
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
        private const val MAX_TREE_NODES = 800
        private const val MAX_DEPTH = 40
        const val MAX_SHOT_EDGE = 1280
        private const val JPEG_QUALITY = 70
        private const val TAP_MS = 60L
        private const val SWIPE_MS = 350L
        private const val SETTLE_MIN_MS = 350L
        private const val SETTLE_QUIET_MS = 300L
        private const val SETTLE_MAX_MS = 2_000L
        private const val POLL_MS = 50L
    }
}
