package com.nova.agent.exec

/** What ActivityLauncher knows at launch time. */
data class LaunchState(
    /** A Nova window is showing. */
    val visible: Boolean,
    /** A keyguard is showing. */
    val locked: Boolean,
    val screenOff: Boolean,
    /** Nova's accessibility service is connected (M5). */
    val accessibility: Boolean,
    /** Nova holds the assistant role and its VoiceInteractionService is bound (M6). */
    val assistant: Boolean,
    val fullScreenIntent: Boolean,
    val overlay: Boolean,
)

/**
 * The order of launch paths to try; ActivityLauncher tries them until one starts. Pure, so it is
 * unit-tested that without the assistant role the plan is the v0.5.0 one (plus the tap notification
 * after an unconfirmed overlay start), and that the ASSISTANT path only slots in for an unlocked
 * phone with the screen on and no Nova window.
 */
object LaunchPlanner {
    fun candidates(s: LaunchState): List<LaunchPath> {
        if (s.visible && !s.locked) return listOf(LaunchPath.DIRECT)
        val fallback = when {
            s.screenOff || s.locked -> if (s.fullScreenIntent) LaunchPath.FULL_SCREEN_INTENT else LaunchPath.TAP_NOTIFICATION
            s.overlay -> LaunchPath.OVERLAY
            else -> LaunchPath.TAP_NOTIFICATION
        }
        val unlockedOn = !s.screenOff && !s.locked
        return buildList {
            if (unlockedOn && s.accessibility) add(LaunchPath.ACCESSIBILITY)
            if (unlockedOn && s.assistant) add(LaunchPath.ASSISTANT)
            add(fallback)
            // An overlay start the trampoline never confirms (blocked silently) falls to the tap notification (M7).
            if (fallback == LaunchPath.OVERLAY) add(LaunchPath.TAP_NOTIFICATION)
        }
    }
}
