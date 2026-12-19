package com.nova.agent.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.nova.agent.graph
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground service (type microphone) that keeps the wake word running with the screen off
 * or the phone locked, and hosts the persistent notification.
 *
 * Android 14+ only allows a microphone FGS to start while Nova is visible, so MainActivity /
 * PushToTalkActivity start it. If the system restarts it later from the background (process
 * death, OxygenOS battery killer), startForeground throws; we then post "tap to resume".
 */
class VoiceService : LifecycleService() {
    private var inForeground = false
        set(value) { field = value; running = value }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            graph.scope.launch { graph.settings.update { it.copy(listeningEnabled = false) } }
            stopEverything()
            return START_NOT_STICKY
        }
        if (!inForeground && !goForeground()) return START_NOT_STICKY
        lifecycleScope.launch { graph.pipeline.enableWakeWord() }
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        val g = graph
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            stopSelf()
            return false
        }
        return try {
            startForeground(NovaNotifications.STATUS_ID, g.notifications.status(currentModel()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            inForeground = true
            g.notifications.cancelRestart()
            observeStatus()
            true
        } catch (e: SecurityException) {
            g.log.error("Can't start mic service from background: ${e.message}")
            g.notifications.postMicNeedsRestart()
            stopSelf()
            false
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            g.log.error("Foreground service not allowed now: ${e.message}")
            g.notifications.postMicNeedsRestart()
            stopSelf()
            false
        }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun observeStatus() {
        val g = graph
        lifecycleScope.launch {
            combine(
                g.pipeline.state, g.audioModes.state, g.pipeline.wakeStatus, g.pipeline.lastReply, g.pipeline.prompts.pending,
            ) { state, route, wake, reply, prompt ->
                StatusModel(state, route.describe(), wake, reply, prompt)
            }.distinctUntilChanged().debounce(150).collect { g.notifications.update(it) }
        }
    }

    private fun currentModel(): StatusModel {
        val p = graph.pipeline
        return StatusModel(p.state.value, graph.audioModes.state.value.describe(), p.wakeStatus.value, p.lastReply.value, p.prompts.pending.value)
    }

    private fun stopEverything() {
        lifecycleScope.launch {
            graph.pipeline.disableWakeWord()
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
        }
    }

    override fun onDestroy() {
        inForeground = false
        graph.scope.launch { graph.pipeline.disableWakeWord() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.nova.agent.action.STOP"

        /** True while the microphone foreground service is up, i.e. Nova may record from the background. */
        @Volatile var running = false
            private set

        /** Call only while a Nova activity is visible (Android 14+ FGS microphone rule). */
        fun start(context: Context) {
            // Without RECORD_AUDIO, startForeground(MICROPHONE) throws and the service would be
            // killed for never calling it, so don't start at all.
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            context.startForegroundService(Intent(context, VoiceService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, VoiceService::class.java).setAction(ACTION_STOP))
        }

        /** User-facing on/off: remembered, so reopening Nova doesn't undo "Stop". */
        fun setListening(context: Context, enabled: Boolean) {
            context.graph.scope.launch { context.graph.settings.update { it.copy(listeningEnabled = enabled) } }
            if (enabled) start(context) else stop(context)
        }
    }
}
