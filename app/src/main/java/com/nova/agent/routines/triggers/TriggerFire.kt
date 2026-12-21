package com.nova.agent.routines.triggers

import com.nova.agent.routines.Routine
import com.nova.agent.routines.RoutineStep

/**
 * What a fired trigger does. A trigger is not the user: by default it only posts "… is ready. Tap
 * to run.", and the tap runs the routine like Run now (every step through ActionExecutor, with its
 * own confirmation). The per-routine opt-in lets a routine made only of [SIMPLE_STEPS] run on the
 * trigger alone, and only on an unlocked, idle phone with the screen on, outside quiet hours; the
 * policy then checks each step again (PolicyContext.unattended). Pure, unit-tested.
 */
object TriggerFire {
    /**
     * Steps that open nothing, ask nothing and read nothing personal. set_alarm, set_timer and
     * play_music start other apps (over whatever is on screen, or as a tap notification that would
     * count as done), and the rest need the user.
     */
    val SIMPLE_STEPS = setOf("next_alarm", "media_control")

    data class Phone(val locked: Boolean, val screenOn: Boolean, val quietHours: Boolean, val idle: Boolean)

    sealed class Action {
        /** Post "… is ready. Tap to run."; [silent] in quiet hours (no sound, no heads-up). */
        data class Notify(val silent: Boolean) : Action()

        /** Run the simple steps now, then post what they did. */
        data object RunSimpleSteps : Action()
    }

    fun canRunAlone(steps: List<RoutineStep>): Boolean = steps.isNotEmpty() && steps.all { it.tool in SIMPLE_STEPS }

    fun decide(routine: Routine, phone: Phone): Action {
        val optIn = routine.trigger?.runSafeSteps == true && canRunAlone(routine.steps)
        return if (optIn && !phone.locked && phone.screenOn && !phone.quietHours && phone.idle) Action.RunSimpleSteps
        else Action.Notify(silent = phone.quietHours)
    }

    fun readyText(name: String) = "$name is ready. Tap to run."
    fun ranTitle(name: String) = "$name ran"
    const val PUBLIC_TITLE = "A routine is ready"
    const val PUBLIC_RAN = "A routine ran"
}
