package com.nova.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.nova.agent.graph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.nova.agent.service.VoiceService

class MainActivity : ComponentActivity() {
    private val tabs = listOf("Chat", "Voice", "Settings", "Debug", "Setup")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val g = graph
        setContent {
            NovaTheme {
                var tab by rememberSaveable { mutableIntStateOf(if (needsSetup()) SETUP_TAB else 0) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            tabs.forEachIndexed { i, name ->
                                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(name.take(1)) }, label = { Text(name) })
                            }
                        }
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (tab) {
                            0 -> ChatScreen(g)
                            1 -> VoiceScreen(g)
                            2 -> SettingsScreen(g)
                            3 -> DebugScreen(g)
                            else -> SetupScreen(g)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The microphone service may only start while Nova is on screen (Android 14+), so this
        // is where it (re)starts, including after "tap to resume".
        val resumeRequested = intent?.action == ACTION_START_LISTENING
        intent?.action = null
        if (!micGranted()) return
        lifecycleScope.launch {
            val enabled = graph.settings.settings.first { true }.listeningEnabled
            if (resumeRequested) VoiceService.setListening(this@MainActivity, true)
            else if (enabled) VoiceService.start(this@MainActivity)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun needsSetup() = !micGranted()

    companion object {
        const val ACTION_START_LISTENING = "com.nova.agent.action.START_LISTENING"
        private const val SETUP_TAB = 4
    }
}
