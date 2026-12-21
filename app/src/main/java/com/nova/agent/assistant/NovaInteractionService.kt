package com.nova.agent.assistant

import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import com.nova.agent.graph

/**
 * Bound by Android only while the user has picked Nova as the default digital assistant (M6,
 * optional). Two things come from it:
 *  - the assistant gesture (long-press home or power, corner swipe) opens Nova's session, which
 *    starts a voice request like the earbud button does;
 *  - while Nova is the active assistant, Android lets it start activities from the background
 *    (the ASSISTANT launch path, checked on Android 17: the start is allowed as
 *    BAL_ALLOW_SAW_PERMISSION), without accessibility or "display over other apps".
 * Nova does not use the assistant's always-on hotword API; its own wake word keeps working as
 * before. Nothing here reads the screen: the session ignores assist data and screenshots.
 */
class NovaInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        // Nova never reads the other app's screen through the assistant: ask the system not to
        // collect its text or a screenshot at all, whatever "Use screen and app data" says.
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
        active = true
        graph.log.info("Assistant: Nova is the default assistant")
    }

    override fun onShutdown() {
        active = false
        super.onShutdown()
    }

    companion object {
        /** True while Android has Nova bound as the default assistant. */
        @Volatile var active: Boolean = false
            private set
    }
}
