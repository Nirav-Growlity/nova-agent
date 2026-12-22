package com.nova.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.lifecycle.lifecycleScope
import com.nova.agent.graph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.nova.agent.service.VoiceService

class MainActivity : ComponentActivity() {
    /** Bumped by ACTION_OPEN_CHAT (a routine's "tap to run"): show Chat, where the run happens. */
    private val openChatRequests = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeOpenChat(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val g = graph
        setContent {
            NovaTheme {
                var tab by rememberSaveable { mutableIntStateOf(if (needsSetup()) SETUP_TAB else 0) }
                // Each tab keeps its saveable state (scroll position, open sub-page) while you're on another tab.
                val tabState = rememberSaveableStateHolder()
                val state by g.pipeline.state.collectAsState()
                val openChat by openChatRequests
                LaunchedEffect(openChat) { if (openChat > 0) tab = 0 }
                Box(Modifier.fillMaxSize().background(Nova.night)) {
                    AmbientBackground(state)
                    Column(Modifier.fillMaxSize()) {
                        AnimatedContent(
                            targetState = tab,
                            transitionSpec = {
                                val dir = if (targetState > initialState) 1 else -1
                                (fadeIn(tween(Motion.ENTER, easing = Motion.EaseOut)) + slideInHorizontally(tween(Motion.ENTER, easing = Motion.EaseOut)) { dir * it / 24 }) togetherWith
                                    (fadeOut(tween(Motion.exit(Motion.QUICK), easing = Motion.EaseOut)) + slideOutHorizontally(tween(Motion.exit(Motion.ENTER), easing = Motion.EaseOut)) { -dir * it / 32 })
                            },
                            modifier = Modifier.weight(1f),
                            label = "tabs",
                        ) { t ->
                            tabState.SaveableStateProvider(t) {
                                when (t) {
                                    0 -> ChatScreen(g)
                                    1 -> VoiceScreen(g)
                                    2 -> SettingsScreen(g, openChat = { tab = 0 })
                                    3 -> DebugScreen(g)
                                    else -> SetupScreen(g)
                                }
                            }
                        }
                        Box {
                            // Scrolling screens fade out above the dock instead of ending on a hard edge.
                            // Talk has its composer there, so it gets no fade.
                            if (tab != 0) Box(Modifier.align(Alignment.TopCenter).offset(y = (-28).dp).fillMaxWidth().height(28.dp)
                                .background(Brush.verticalGradient(*easedStops(Nova.night.copy(alpha = 0.9f), from = 0f, to = 1f))))
                            NovaNavBar(tab, state) { tab = it }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        // The microphone service may only start while Nova is on screen (Android 14+), so this
        // is where it (re)starts, including after "tap to resume".
        // Location permission may have changed in Android settings: place triggers follow it.
        graph.rearmPlaces("resume")
        // Notifications may just have been allowed: show the reminders that waited for that.
        graph.scope.launch { graph.rearmReminders("resume") }
        val resumeRequested = intent?.action == ACTION_START_LISTENING
        intent?.action = null
        if (!micGranted()) return
        lifecycleScope.launch {
            val enabled = graph.settings.settings.first { true }.listeningEnabled
            if (resumeRequested) VoiceService.setListening(this@MainActivity, true)
            else if (enabled) VoiceService.start(this@MainActivity)
        }
    }

    override fun onPause() {
        isResumed = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeOpenChat(intent)
    }

    private fun takeOpenChat(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_CHAT) return
        intent.action = null
        openChatRequests.intValue++
    }

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun needsSetup() = !micGranted()

    companion object {
        const val ACTION_START_LISTENING = "com.nova.agent.action.START_LISTENING"
        const val ACTION_OPEN_CHAT = "com.nova.agent.action.OPEN_CHAT"

        /** Nova's main screen is in front (a routine's tap run waits for it). */
        @Volatile var isResumed = false
            private set
        private const val SETUP_TAB = 4
    }
}
