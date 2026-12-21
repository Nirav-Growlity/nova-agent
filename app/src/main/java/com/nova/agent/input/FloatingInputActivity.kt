package com.nova.agent.input

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.nova.agent.core.InputChannel
import com.nova.agent.graph
import com.nova.agent.ui.NovaSheet
import com.nova.agent.ui.NovaTheme

/**
 * Translucent typing sheet with the keyboard up (widgets can't host text fields). Opened by the
 * widget "Type" button, the QS tile, and Android's share sheet (text and links).
 */
class FloatingInputActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isShare = intent.action == Intent.ACTION_SEND
        val channel = if (isShare) InputChannel.SHARE
        // Exported activity: only text channels may be claimed, never a voice one.
        else intent.getStringExtra(EXTRA_CHANNEL)?.let { runCatching { InputChannel.valueOf(it) }.getOrNull() }
            ?.takeIf { it.isText && it != InputChannel.SHARE } ?: InputChannel.WIDGET_TEXT
        val shared = if (isShare) sharedText(intent) else null
        val openedAt = System.currentTimeMillis()

        // Typed commands need an unlocked phone; ask for unlock if a keyguard is up.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) keyguard.requestDismissKeyguard(this, null)

        setContent {
            NovaTheme {
                NovaSheet(graph, channel, showInput = true, openedAt = openedAt, shared = shared, onDismiss = ::finish)
            }
        }
    }

    private fun sharedText(intent: Intent): String? {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        return listOfNotNull(subject, body).joinToString("\n").ifBlank { null }
    }

    companion object {
        const val EXTRA_CHANNEL = "com.nova.agent.extra.CHANNEL"

        fun intent(context: Context, channel: InputChannel) =
            Intent(context, FloatingInputActivity::class.java)
                .putExtra(EXTRA_CHANNEL, channel.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
