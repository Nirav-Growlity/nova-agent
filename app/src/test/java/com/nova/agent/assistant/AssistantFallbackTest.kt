package com.nova.agent.assistant

import com.nova.agent.exec.LaunchPath
import com.nova.agent.exec.LaunchPlanner
import com.nova.agent.exec.LaunchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nova as the default assistant is optional: without it, everything must behave exactly as in v0.5.0. */
class AssistantFallbackTest {

    /**
     * ActivityLauncher's v0.5.0 decision, copied: the first path it tries, then where a refused
     * accessibility start falls to. Since M7 an overlay start that the trampoline never confirms
     * falls to the tap notification too (OxygenOS can block it silently).
     */
    private fun v050(s: LaunchState): List<LaunchPath> = v050Only(s).let { if (it.last() == LaunchPath.OVERLAY) it + LaunchPath.TAP_NOTIFICATION else it }

    private fun v050Only(s: LaunchState): List<LaunchPath> {
        val after = when {
            s.screenOff || s.locked -> if (s.fullScreenIntent) LaunchPath.FULL_SCREEN_INTENT else LaunchPath.TAP_NOTIFICATION
            s.overlay -> LaunchPath.OVERLAY
            else -> LaunchPath.TAP_NOTIFICATION
        }
        return when {
            s.visible && !s.locked -> listOf(LaunchPath.DIRECT)
            !s.screenOff && !s.locked && s.accessibility -> listOf(LaunchPath.ACCESSIBILITY, after)
            else -> listOf(after)
        }
    }

    private fun allStates(assistant: Boolean) = sequence {
        val b = listOf(false, true)
        for (v in b) for (l in b) for (o in b) for (a in b) for (f in b) for (ov in b)
            yield(LaunchState(visible = v, locked = l, screenOff = o, accessibility = a, assistant = assistant, fullScreenIntent = f, overlay = ov))
    }

    @Test fun `without the assistant role every launch plan is the v0_5_0 one`() {
        for (s in allStates(assistant = false)) assertEquals(s.toString(), v050(s), LaunchPlanner.candidates(s))
    }

    @Test fun `as the assistant, Nova tries its session after accessibility and before the old fallbacks`() {
        val unlockedBackground = LaunchState(visible = false, locked = false, screenOff = false, accessibility = false, assistant = true, fullScreenIntent = true, overlay = true)
        assertEquals(listOf(LaunchPath.ASSISTANT, LaunchPath.OVERLAY, LaunchPath.TAP_NOTIFICATION), LaunchPlanner.candidates(unlockedBackground))
        val withA11y = unlockedBackground.copy(accessibility = true)
        assertEquals(listOf(LaunchPath.ACCESSIBILITY, LaunchPath.ASSISTANT, LaunchPath.OVERLAY, LaunchPath.TAP_NOTIFICATION), LaunchPlanner.candidates(withA11y))
    }

    @Test fun `an unconfirmed overlay start always has the tap notification after it`() {
        for (s in allStates(assistant = true) + allStates(assistant = false)) {
            val plan = LaunchPlanner.candidates(s)
            if (LaunchPath.OVERLAY in plan) assertEquals(s.toString(), LaunchPath.TAP_NOTIFICATION, plan.last())
        }
    }

    @Test fun `the assistant path is never used locked or with the screen off, or when a Nova window is up`() {
        for (s in allStates(assistant = true)) {
            val plan = LaunchPlanner.candidates(s)
            if (s.locked || s.screenOff || (s.visible && !s.locked)) assertTrue(s.toString(), LaunchPath.ASSISTANT !in plan)
            // Removing ASSISTANT always gives back the v0.5.0 plan.
            assertEquals(s.toString(), v050(s), plan - LaunchPath.ASSISTANT)
        }
    }

    // --- recognizer --------------------------------------------------------------------------

    private val nova = Recognizer("com.nova.agent", "com.nova.agent.assistant.NovaRecognitionService")
    private val google = Recognizer("com.google.android.googlequicksearchbox", "com.google.android.voicesearch.serviceapi.GoogleRecognitionService")
    private val asi = Recognizer("com.google.android.as", "com.google.android.apps.miphone.aiai.speech.AiaiSpeechRecognitionService")
    private val other = Recognizer("org.example.speech", "org.example.speech.Service")

    @Test fun `the proxy never picks Nova itself and prefers Google`() {
        assertEquals(google, RecognizerChoice.pick(listOf(nova, other, google, asi), "com.nova.agent"))
        assertEquals(other, RecognizerChoice.pick(listOf(nova, other), "com.nova.agent"))
        assertNull(RecognizerChoice.pick(listOf(nova), "com.nova.agent"))
    }

    @Test fun `Nova's own recognizer is redirected only when the default would be Nova's proxy`() {
        val all = listOf(nova, google)
        assertNull(RecognizerChoice.forNova(isAssistant = false, systemDefault = nova, available = all, ownPackage = "com.nova.agent"))
        // Seen on Android 17: the default stays Google's after Nova takes the role.
        assertNull(RecognizerChoice.forNova(isAssistant = true, systemDefault = asi, available = all, ownPackage = "com.nova.agent"))
        assertEquals(google, RecognizerChoice.forNova(isAssistant = true, systemDefault = nova, available = all, ownPackage = "com.nova.agent"))
        assertEquals(google, RecognizerChoice.forNova(isAssistant = true, systemDefault = null, available = all, ownPackage = "com.nova.agent"))
    }
}
