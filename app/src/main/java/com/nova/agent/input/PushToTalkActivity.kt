package com.nova.agent.input

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.nova.agent.core.InputChannel
import com.nova.agent.graph
import com.nova.agent.ui.MainActivity
import com.nova.agent.ui.NovaSheet
import com.nova.agent.ui.NovaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Push-to-talk (widget "Mic", QS tile long-press): listens immediately, no wake word. Being
 * visible gives the recognizer while-in-use mic access even if the voice service is off.
 */
class PushToTalkActivity : ComponentActivity() {
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        val openedAt = System.currentTimeMillis()
        setContent {
            NovaTheme { NovaSheet(graph, InputChannel.VOICE_PUSH_TO_TALK, showInput = false, openedAt = openedAt, onDismiss = ::finish) }
        }
        started = savedInstanceState?.getBoolean(KEY_STARTED) ?: false
    }

    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        val pipeline = graph.pipeline
        pipeline.pushToTalk()
        lifecycleScope.launch {
            withTimeoutOrNull(3_000) { pipeline.state.first { it.isBusy } }
            withTimeoutOrNull(120_000) { pipeline.state.first { !it.isBusy } }
            delay(2_000)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_STARTED, started)
    }

    private companion object { const val KEY_STARTED = "started" }
}
