package com.nova.agent.input

import android.app.RemoteInput
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.nova.agent.core.InputChannel
import com.nova.agent.graph
import com.nova.agent.pipeline.PromptAnswer
import com.nova.agent.service.NovaNotifications
import com.nova.agent.ui.NovaSheet
import com.nova.agent.ui.NovaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Target of the notification's inline reply and Yes/No/Cancel actions. It's a visible
 * (translucent) activity on purpose: while it's on screen Android lets Nova open Maps or other
 * apps, which a BroadcastReceiver could not do. It closes itself once Nova is done.
 */
class NotificationActionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val g = graph
        val openedAt = System.currentTimeMillis()
        if (savedInstanceState == null) {
            when (intent.action) {
                ACTION_REPLY -> RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(NovaNotifications.KEY_TEXT_REPLY)?.toString()
                    ?.let { g.pipeline.submitText(it, InputChannel.NOTIFICATION_REPLY) }
                ACTION_YES -> g.pipeline.prompts.answer(PromptAnswer.Yes, promptId())
                ACTION_NO -> g.pipeline.prompts.answer(PromptAnswer.No, promptId())
                ACTION_CANCEL -> g.pipeline.prompts.answer(PromptAnswer.Cancel, promptId())
            }
        }
        setContent {
            NovaTheme { NovaSheet(g, InputChannel.NOTIFICATION_REPLY, showInput = false, openedAt = openedAt, onDismiss = ::finish) }
        }
        lifecycleScope.launch {
            // Wait for the request to start, then for Nova to go idle, then linger briefly.
            withTimeoutOrNull(3_000) { g.pipeline.state.first { it.isBusy } }
            withTimeoutOrNull(120_000) { g.pipeline.state.first { !it.isBusy && g.pipeline.prompts.pending.value == null } }
            delay(2_500)
            finish()
        }
    }

    /** -1 (missing) never matches a real prompt id, so an extra-less intent answers nothing. */
    private fun promptId(): Int = intent.getIntExtra(EXTRA_PROMPT_ID, -1)

    companion object {
        const val EXTRA_PROMPT_ID = "com.nova.agent.extra.PROMPT_ID"
        const val ACTION_REPLY = "com.nova.agent.action.REPLY"
        const val ACTION_YES = "com.nova.agent.action.YES"
        const val ACTION_NO = "com.nova.agent.action.NO"
        const val ACTION_CANCEL = "com.nova.agent.action.CANCEL"
    }
}
