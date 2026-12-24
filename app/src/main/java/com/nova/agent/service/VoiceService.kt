package com.nova.agent.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.nova.agent.graph
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service (type microphone) that keeps the wake word running with the screen off
 * or the phone locked, and hosts the persistent notification.
 *
 * Android 14+ only allows a microphone FGS to start while Nova is visible, so MainActivity /
 * PushToTalkActivity start it. If the system restarts it later from the background (process
 * death, OxygenOS battery killer), startForeground throws; we then post "tap to resume".
 *
 * With listening off, the earbud button starts it for one request only ([listenOnce]): no wake
 * word, and it stops as soon as that request is done. A request that works inside another app
 * holds it too ([holdForTask]), so Nova can hear the answer to a question while that app is in front.
 */
class VoiceService : LifecycleService() {
    /** Started to keep listening for the wake word, not just for one earbud-button request. */
    private var listening = false
    /** Earbud-button requests this service was started for that aren't done yet. */
    private var pendingOnce = 0
    /** Waits for the end of the request that holds the service ([holdForTask]). */
    private var holdJob: Job? = null
    private var lastStartId = 0
    private var inForeground = false
        set(value) { field = value; running = value }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            graph.scope.launch { graph.settings.update { it.copy(listeningEnabled = false) } }
            stopEverything()
            return START_NOT_STICKY
        }
        val once = intent?.action == ACTION_ONCE
        val hold = intent?.action == ACTION_HOLD
        if (!inForeground && !goForeground(once || hold)) return START_NOT_STICKY
        if (hold) {
            holdJob?.cancel()
            holdJob = lifecycleScope.launch {
                held.first { !it }
                finishOnce()
            }
            return if (listening) START_STICKY else START_NOT_STICKY
        }
        if (once) {
            pendingOnce++
            lifecycleScope.launch {
                graph.pipeline.mediaButton()?.join()
                pendingOnce--
                finishOnce()
            }
            return if (listening) START_STICKY else START_NOT_STICKY
        }
        listening = true
        lifecycleScope.launch { graph.pipeline.enableWakeWord() }
        return START_STICKY
    }

    /** The mic goes off again, unless listening was turned on meanwhile (or is about to be). */
    private fun finishOnce() {
        if (listening || pendingOnce > 0 || held.value || !stopSelfResult(lastStartId)) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
    }

    /** [once]: leave the "tap to resume" notice alone. It is about listening, not about this request. */
    private fun goForeground(once: Boolean): Boolean {
        val g = graph
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            stopSelf()
            return false
        }
        return try {
            startForeground(NovaNotifications.STATUS_ID, g.notifications.status(currentModel()), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            inForeground = true
            if (!once) g.notifications.cancelRestart()
            observeStatus()
            true
        } catch (e: SecurityException) {
            g.log.error("Can't start mic service from background: ${e.message}")
            if (!once) g.notifications.postMicNeedsRestart()
            stopSelf()
            false
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            g.log.error("Foreground service not allowed now: ${e.message}")
            if (!once) g.notifications.postMicNeedsRestart()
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
        listening = false
        holdJob?.cancel() // or it would end the service before the wake word is off
        held.value = false
        lifecycleScope.launch {
            graph.pipeline.disableWakeWord()
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
        }
    }

    override fun onDestroy() {
        inForeground = false
        // Not after a single request: nothing to turn off, and it would cancel a typed one that just began.
        if (listening) graph.scope.launch { graph.pipeline.disableWakeWord() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.nova.agent.action.STOP"
        private const val ACTION_ONCE = "com.nova.agent.action.LISTEN_ONCE"
        private const val ACTION_HOLD = "com.nova.agent.action.HOLD_MIC"
        private const val HOLD_WAIT_MS = 1_500L
        private val held = MutableStateFlow(false)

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

        /** One earbud-button request while listening is off. Same visibility rule as [start]. */
        fun listenOnce(context: Context) {
            try {
                context.startForegroundService(Intent(context, VoiceService::class.java).setAction(ACTION_ONCE))
            } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
                context.graph.log.error("Earbud button: Android didn't allow the mic now: ${e.message}")
            }
        }

        /**
         * Keeps Nova allowed to use the mic while another app is in front, until [releaseHold]. It
         * records nothing by itself. Only works while Nova is still on screen (Android 14+), so call
         * it before opening the other app. Returns whether Nova will be able to listen.
         */
        suspend fun holdForTask(context: Context): Boolean {
            if (running) { // already up, for the wake word or the earbud button; stay up if that ends first
                if (!held.value) {
                    held.value = true
                    if (!requestHold(context)) held.value = false // nobody would be waiting for the release
                }
                return true
            }
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
            if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
            held.value = true
            if (requestHold(context)) withTimeoutOrNull(HOLD_WAIT_MS) { while (!running) delay(20) }
            if (!running) held.value = false
            return running
        }

        private fun requestHold(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, VoiceService::class.java).setAction(ACTION_HOLD))
            true
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            context.graph.log.error("App task: Android didn't allow the mic now: ${e.message}")
            false
        }

        /** The request is over. Harmless when nothing is held. */
        fun releaseHold() { held.value = false }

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
