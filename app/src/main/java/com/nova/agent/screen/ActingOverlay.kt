package com.nova.agent.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.nova.agent.core.quietly
import com.nova.agent.pipeline.PendingPrompt
import com.nova.agent.pipeline.PromptAnswer
import com.nova.agent.pipeline.PromptBroker
import com.nova.agent.ui.Nova
import com.nova.agent.ui.NovaButton
import com.nova.agent.ui.NovaIcons
import com.nova.agent.ui.NovaTheme
import com.nova.agent.ui.StateDot
import com.nova.agent.ui.Tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The pocket-safety layer while Nova drives another app. A transparent, full-screen accessibility
 * overlay catches every touch, so a pocket or a stray finger can't tap the app underneath, and any
 * touch outside its own buttons stops Nova at once. A small card says Nova is acting (gold dot),
 * what it is doing, and has a Stop button; when Nova asks for a yes it shows Yes / No there too.
 *
 * Nova's own taps are node actions (ACTION_CLICK etc.), which don't go through the touch system,
 * so the overlay doesn't block them. Only a coordinate tap (vision fallback) is real injected
 * input: [passThrough] lets it reach the app for the few milliseconds it takes.
 */
class ActingOverlay(
    private val service: AccessibilityService,
    private val prompts: PromptBroker,
    private val onStop: (String) -> Unit,
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val _status = MutableStateFlow("Starting")
    val status: StateFlow<String> = _status
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Nova is acting"
    }

    fun setStatus(text: String) { _status.value = text }

    fun show() {
        if (view != null) return
        val lifecycle = OverlayOwner()
        val compose = ComposeView(service).apply {
            setViewTreeLifecycleOwner(lifecycle)
            setViewTreeSavedStateRegistryOwner(lifecycle)
            setContent { NovaTheme { OverlayContent(status, prompts, onStop) } }
        }
        lifecycle.start()
        if (runCatching { wm.addView(compose, params) }.isSuccess) {
            view = compose
            owner = lifecycle
        } else {
            lifecycle.stop()
        }
    }

    fun hide() {
        view?.let { v -> quietly { wm.removeView(v) } }
        owner?.stop()
        view = null
        owner = null
    }

    /**
     * Lets an injected gesture through to the app: the window stops taking touches while
     * [block] runs. Kept as short as possible, since a real touch in that moment isn't caught.
     */
    suspend fun <T> passThrough(block: suspend () -> T): T {
        val v = view ?: return block()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        quietly { wm.updateViewLayout(v, params) }
        delay(LAYOUT_SETTLE_MS)
        try {
            return block()
        } finally {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (view === v) quietly { wm.updateViewLayout(v, params) }
        }
    }

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

        fun start() {
            savedState.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            if (registry.currentState != Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        const val LAYOUT_SETTLE_MS = 48L
    }
}

@Composable
private fun OverlayContent(status: StateFlow<String>, prompts: PromptBroker, onStop: (String) -> Unit) {
    val text by status.collectAsState()
    val pending by prompts.pending.collectAsState()
    Box(Modifier.fillMaxSize()) {
        // Everything outside the card: any touch is a hard stop.
        Spacer(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onStop("you touched the screen")
                }
            }
        )
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = Nova.surface,
            contentColor = Nova.text,
            border = BorderStroke(1.dp, Nova.line),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StateDot(Nova.ember, live = true)
                    Column(Modifier.weight(1f)) {
                        Text("Nova is acting", style = MaterialTheme.typography.titleSmall, color = Nova.text)
                        Text(text, style = MaterialTheme.typography.bodySmall, color = Nova.textDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    NovaButton("Stop", { onStop("you tapped Stop") }, tone = Tone.Tonal, icon = NovaIcons.Stop)
                }
                when (val p = pending) {
                    is PendingPrompt.Confirm -> {
                        Text(p.text, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NovaButton("Yes", { prompts.answer(PromptAnswer.Yes, p.id) }, Modifier.weight(1f), icon = NovaIcons.Check)
                            NovaButton("No", { prompts.answer(PromptAnswer.No, p.id) }, Modifier.weight(1f), tone = Tone.Ghost, icon = NovaIcons.Close)
                        }
                    }
                    is PendingPrompt.Question -> {
                        Text(p.text, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                        Text(
                            "Answer out loud, or reply from Nova's notification.",
                            style = MaterialTheme.typography.bodySmall, color = Nova.textDim,
                        )
                    }
                    else -> Text("Touch anywhere else to stop.", style = MaterialTheme.typography.bodySmall, color = Nova.textFaint)
                }
            }
        }
    }
}
