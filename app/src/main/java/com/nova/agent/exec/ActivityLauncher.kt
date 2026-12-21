package com.nova.agent.exec

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.nova.agent.assistant.AssistantRole
import com.nova.agent.assistant.NovaInteractionService
import com.nova.agent.core.EventLog
import com.nova.agent.core.LockState
import com.nova.agent.core.NovaEvent
import com.nova.agent.core.quietly
import com.nova.agent.service.NovaAccessibilityService
import com.nova.agent.service.NovaNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class LaunchPath {
    /** A Nova window is visible, so Android lets us start activities normally. */
    DIRECT,
    /**
     * Unlocked, screen on, Nova's accessibility service connected: it starts the activity itself.
     * Accessibility services are exempt from the background-launch block (M5).
     */
    ACCESSIBILITY,
    /**
     * Unlocked, screen on, Nova is the default digital assistant (M6, optional) on Android 17+:
     * Android lets the active assistant start activities from the background, so Nova starts it
     * directly (seen on Android 17 as BAL_ALLOW_SAW_PERMISSION, from the role's overlay grant).
     */
    ASSISTANT,
    /** Screen off / locked: full-screen intent opens a show-when-locked trampoline, which starts the target. */
    FULL_SCREEN_INTENT,
    /** Unlocked, another app in front: a 1x1 overlay window makes Nova "visible" for the launch. */
    OVERLAY,
    /** Everything else was blocked: a notification the user taps. */
    TAP_NOTIFICATION,
}

data class LaunchResult(val path: LaunchPath, val started: Boolean, val needsUserTap: Boolean, val behindLock: Boolean) {
    fun describeFor(what: String): String = when {
        needsUserTap -> "$what: Android blocked starting it from the background, so Nova posted a notification. " +
            "Tell the user to tap the Nova notification to open it."
        behindLock -> "$what: started. The phone is locked, so it will be on screen once the user unlocks."
        started -> "$what: started."
        else -> "$what: failed to start."
    }
}

/**
 * Starts activities from wherever Nova is (foreground, background service, screen off, locked).
 *
 * Android 14+ blocks background activity starts (BAL) for apps without a visible window, and a
 * foreground service does not count. So:
 *  - Text channels always run inside a visible Nova activity (chat, floating input, notification
 *    reply sheet, push-to-talk card) → DIRECT.
 *  - Voice with screen off / locked → FULL_SCREEN_INTENT (needs "full-screen notifications"
 *    permission, which Android 14+ does not grant by default to non-call apps).
 *  - Voice with the phone unlocked in another app → ACCESSIBILITY when Nova's accessibility
 *    service is on (exempt from the block), else OVERLAY if "Display over other apps" is
 *    granted (Android 15+ only honours that permission while an overlay window is showing, hence
 *    the 1x1 window), otherwise the full-screen intent degrades to a heads-up the user taps.
 * Every launch logs which path ran so on-device behaviour can be documented.
 */
class ActivityLauncher(
    private val context: Context,
    private val lockState: LockState,
    private val notifications: NovaNotifications,
    private val log: EventLog,
    private val acks: LaunchAcks,
) {
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    val hasVisibleActivity: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /**
     * A full-screen intent only fires if the permission is granted *and* the user hasn't muted
     * notifications or turned the launch channel down below HIGH; otherwise it silently does nothing.
     */
    val canUseFullScreenIntent: Boolean
        get() = notificationManager.canUseFullScreenIntent() &&
            notificationManager.areNotificationsEnabled() &&
            (notificationManager.getNotificationChannel(NovaNotifications.CHANNEL_LAUNCH)?.importance
                ?: NotificationManager.IMPORTANCE_NONE) >= NotificationManager.IMPORTANCE_HIGH
    val canDrawOverlays: Boolean get() = Settings.canDrawOverlays(context)

    suspend fun launch(target: Intent, label: String): LaunchResult = withContext(Dispatchers.Main) {
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val screenOff = !lockState.isScreenOn
        val locked = lockState.isKeyguardShowing
        val a11y = NovaAccessibilityService.instance.value
        val assistant = assistantCanStart()
        val state = LaunchState(
            visible = hasVisibleActivity, locked = locked, screenOff = screenOff, accessibility = a11y != null,
            assistant = assistant, fullScreenIntent = canUseFullScreenIntent, overlay = canDrawOverlays,
        )
        // ACCESSIBILITY can refuse (the service is shutting down); then the next path is tried.
        // ASSISTANT and OVERLAY start Nova's trampoline, which acks once it is on screen: Android
        // blocks a refused background start silently, so no ack in time means "blocked, try the next
        // path" (M7). The last path always gives a result.
        var result: LaunchResult? = null
        val blocked = mutableListOf<LaunchPath>()
        for (path in LaunchPlanner.candidates(state)) {
            result = when (path) {
                LaunchPath.DIRECT -> {
                    context.startActivity(target)
                    LaunchResult(path, started = true, needsUserTap = false, behindLock = false)
                }
                LaunchPath.ACCESSIBILITY ->
                    if (a11y != null && runCatching { a11y.startActivity(target) }.isSuccess) {
                        LaunchResult(path, started = true, needsUserTap = false, behindLock = false)
                    } else null
                LaunchPath.ASSISTANT ->
                    if (assistant && startConfirmed(target) { context.startActivity(it) }) {
                        LaunchResult(path, started = true, needsUserTap = false, behindLock = false)
                    } else { if (assistant) blocked += path; null }
                LaunchPath.FULL_SCREEN_INTENT -> {
                    notifications.postLaunch(label, target, fullScreen = true)
                    LaunchResult(path, started = true, needsUserTap = false, behindLock = lockState.isDeviceLocked)
                }
                LaunchPath.OVERLAY ->
                    if (launchWithOverlay(target)) LaunchResult(path, started = true, needsUserTap = false, behindLock = false)
                    else { blocked += path; null }
                LaunchPath.TAP_NOTIFICATION -> {
                    val lockedOrOff = screenOff || locked
                    notifications.postLaunch(label, target, fullScreen = !lockedOrOff && canUseFullScreenIntent)
                    LaunchResult(path, started = false, needsUserTap = true, behindLock = lockedOrOff)
                }
            }
            if (result != null) break
        }
        val done = checkNotNull(result) { "LaunchPlanner always ends with a path that can't refuse" }
        log.add(
            NovaEvent.Launch(
                label, done.path.name + blocked.joinToString("") { " ($it: no ack)" },
                "screenOn=${!screenOff} keyguard=$locked visible=$hasVisibleActivity a11y=${a11y != null} " +
                    "assistant=$assistant fsi=$canUseFullScreenIntent overlay=$canDrawOverlays"
            )
        )
        done
    }

    /**
     * The ASSISTANT path is used only where it was checked: on Android 17 the bound default
     * assistant may start activities from the background without showing a window. On older
     * versions the overlay permission that comes with the assistant role makes OVERLAY work.
     */
    private fun assistantCanStart(): Boolean =
        Build.VERSION.SDK_INT >= ASSISTANT_PATH_MIN_SDK && NovaInteractionService.active && AssistantRole.isHeld(context)

    /**
     * Starts [target] through the trampoline with a one-time ack id and waits for the trampoline to
     * say it is on screen. False if Android blocked the start (no ack) or threw.
     */
    private suspend fun startConfirmed(target: Intent, start: (Intent) -> Unit): Boolean {
        val id = acks.issue()
        val trampoline = Intent(context, LaunchTrampolineActivity::class.java)
            .putExtra(LaunchTrampolineActivity.EXTRA_TARGET, target)
            .putExtra(LaunchTrampolineActivity.EXTRA_ACK, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        if (runCatching { start(trampoline) }.isFailure) {
            acks.await(id, 0) // expire it
            return false
        }
        return acks.await(id, LaunchAcks.TIMEOUT_MS)
    }

    /** True once the trampoline confirmed it started while the overlay made Nova visible. */
    private suspend fun launchWithOverlay(target: Intent): Boolean {
        val wm = context.getSystemService(WindowManager::class.java)
        val view = View(context)
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val added = runCatching { wm.addView(view, params) }.isSuccess
        try {
            delay(OVERLAY_SETTLE_MS) // let the window actually become visible before the BAL check
            return startConfirmed(target) { context.startActivity(it) }
        } finally {
            if (added) quietly { wm.removeView(view) }
        }
    }

    private companion object {
        const val OVERLAY_SETTLE_MS = 120L
        const val ASSISTANT_PATH_MIN_SDK = 37
    }
}
