package com.nova.agent.input

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import com.nova.agent.graph
import com.nova.agent.service.VoiceService

/**
 * Silent trigger (M3): long-pressing the earbud / headset button makes Android send
 * ACTION_VOICE_COMMAND ("start voice recognition") to the app the user picked for it. Nova then
 * listens without a wake word.
 *
 * Any app can send this intent too, so it is handled defensively: no extras are read, nothing is
 * shown (it finishes at once, also over the lock screen), and the request gets no extra trust
 * (see NovaPipeline.mediaButton). Listening needs the microphone service to be running already;
 * once this invisible activity finishes, Nova is in the background and may only record through it.
 */
class VoiceTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val g = graph
        when {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                g.log.info("Media button: microphone permission missing")
            !VoiceService.running ->
                g.log.info("Media button ignored: turn on listening in Nova first")
            savedInstanceState == null -> g.pipeline.mediaButton()
        }
        finish()
    }
}
