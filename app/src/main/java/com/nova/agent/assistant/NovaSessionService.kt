package com.nova.agent.assistant

import android.Manifest
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.nova.agent.graph
import com.nova.agent.service.VoiceService
import com.nova.agent.ui.MainActivity

class NovaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = NovaSession(this)
}

/**
 * Nova's assistant session, shown for the assistant gesture. It has no UI of its own: it starts
 * a voice request (or opens Nova when listening is off) and hides at once.
 *
 * Assist data (the other app's view tree, its content and a screenshot) is never used: Nova
 * reads another app's screen only during a use_app task the user asked for (M5), never because
 * the assistant gesture was made.
 */
class NovaSession(context: Context) : VoiceInteractionSession(context) {

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        onAssistantGesture()
        hide()
    }

    private fun onAssistantGesture() {
        val g = context.graph
        when {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED || !VoiceService.running -> {
                // Listening isn't on: open Nova instead, where the user can type or turn it on.
                g.log.info("Assistant gesture: listening is off, opening Nova")
                runCatching {
                    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            else -> g.pipeline.assistantGesture()
        }
    }

    // Assist data and screenshots are dropped unread.
    override fun onHandleAssist(state: AssistState) = Unit
    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) = Unit
    override fun onHandleScreenshot(screenshot: Bitmap?) = Unit
}
