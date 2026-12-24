package com.nova.agent.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.nova.agent.NovaApp
import com.nova.agent.screen.ActingOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Nova's hands in other apps (M5). Idle, it listens to almost nothing: only while a task runs
 * does it ask for content-change and key events (to know when a screen has settled, and to stop
 * at the press of any hardware key). It never acts on its own: ScreenAgent drives it, and every
 * tap and type has passed ActionPolicy first. With the user's one-time grant, [AccessibilitySwitch]
 * keeps it off altogether between tasks, because payment apps may refuse to work while it is on.
 */
class NovaAccessibilityService : AccessibilityService() {

    /** Last time the screen changed while driving, for "wait until the UI settles". */
    @Volatile var lastEventAt = 0L
        private set

    private var onUserInterrupt: ((String) -> Unit)? = null
    var overlay: ActingOverlay? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        setDriving(false)
        _instance.value = this
        val graph = (application as? NovaApp)?.graph ?: return
        graph.log.info("Accessibility service connected")
        // Turned on by hand while Nova manages it: off again, or payment apps would stop working.
        // During a task this does nothing.
        graph.scope.launch { graph.accessibility.turnOffIfIdle() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (onUserInterrupt != null) lastEventAt = System.currentTimeMillis()
    }

    /** Any hardware key (volume, power) while Nova drives the screen stops it. Never consumed. */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event?.action == KeyEvent.ACTION_DOWN) onUserInterrupt?.invoke("a button was pressed")
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        endDriving()
        if (_instance.value === this) _instance.value = null
        super.onDestroy()
    }

    /**
     * Start a task: show the pocket-safety overlay and listen for anything the user does.
     * [onInterrupt] is called (on the main thread) with a reason when the user touches the
     * screen outside the overlay's buttons, presses a key, or taps Stop.
     */
    fun beginDriving(overlay: ActingOverlay, onInterrupt: (String) -> Unit) {
        onUserInterrupt = onInterrupt
        lastEventAt = System.currentTimeMillis()
        setDriving(true)
        this.overlay = overlay
        overlay.show()
    }

    fun endDriving() {
        onUserInterrupt = null
        overlay?.hide()
        overlay = null
        setDriving(false)
    }

    private fun setDriving(driving: Boolean) {
        val info = serviceInfo ?: return
        info.eventTypes = if (driving) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        } else {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        val base = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        // While driving also: type into the box that has the cursor, like a keyboard does.
        info.flags = if (driving) {
            base or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
        } else base
        info.notificationTimeout = if (driving) 50 else 500
        serviceInfo = info
    }

    companion object {
        private val _instance = MutableStateFlow<NovaAccessibilityService?>(null)
        /** The connected service, or null when the user hasn't turned it on. */
        val instance: StateFlow<NovaAccessibilityService?> = _instance

        fun component(context: Context) = ComponentName(context, NovaAccessibilityService::class.java)
    }
}
