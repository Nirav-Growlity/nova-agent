package com.nova.agent.input

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import com.nova.agent.graph
import com.nova.agent.service.VoiceService

/**
 * Silent trigger (M3): the earbud / headset gesture for the assistant (long-press, or whatever the
 * earbuds' own settings assign, e.g. triple tap) makes Android send ACTION_VOICE_COMMAND ("start
 * voice recognition") to the app the user picked for it. Nova then listens without a wake word.
 *
 * Any app can send this intent too, so it is handled defensively: no extras are read, nothing is
 * shown (it finishes at once, also over the lock screen), and the request gets no extra trust
 * (see NovaPipeline.mediaButton). Once this invisible activity finishes, Nova is in the background
 * and may only record through the microphone service. If listening is off, that service is started
 * for this one request, and only with earphones connected: without them no earbud was pressed.
 */
class VoiceTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val g = graph
        when {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                g.log.info("Media button: microphone permission missing")
            savedInstanceState != null -> Unit // recreated: this press was already handled
            VoiceService.running -> g.pipeline.mediaButton()
            g.audioModes.state.value.run { headsetMic ?: headsetOutput } == null ->
                g.log.info("Media button ignored: listening is off and no earphones are connected")
            else -> VoiceService.listenOnce(this)
        }
        finish()
    }
}
