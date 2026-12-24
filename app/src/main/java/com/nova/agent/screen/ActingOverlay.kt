package com.nova.agent.screen

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
import androidx.compose.ui.platform.AbstractComposeView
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
import kotlin.math.abs

/**
 * The pocket-safety layer while Nova drives another app. A transparent, full-screen accessibility
 * overlay catches every touch, so a pocket or a stray finger can't tap the app underneath, and any
 * touch outside its own buttons stops Nova at once. A small card says Nova is acting (gold dot),
 * what it is doing, and has a Stop button; when Nova asks for a yes it shows Yes / No there too.
 *
 * Nova's own taps are node actions (ACTION_CLICK etc.), which don't go through the touch system,
 * so the overlay doesn't block them. Only a coordinate tap or a swipe is real injected input:
 * [inject] lets it reach the app for the few milliseconds it takes.
 */
class ActingOverlay(
    private val service: AccessibilityService,
    private val prompts: PromptBroker,
    private val onStop: (String) -> Unit,
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val _status = MutableStateFlow("Starting")
    val status: StateFlow<String> = _status
    private var view: View? = null
    private var owner: OverlayOwner? = null
    /** Where Nova's own gesture starts, and until when a touch right there is taken for it. */
    private var ownTouch: Pair<Int, Int>? = null
    private var ownUntil = 0L
    private var lastTouch: Pair<Float, Float>? = null
    /** Nova's own gesture landed on this window instead of the app. */
    private var caughtOwn = false
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        // Kept on: the screen turning off stops the task, and nobody touches it while Nova works.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Nova is acting"
    }

    fun setStatus(text: String) { _status.value = text }

    fun show() {
        if (view != null) return
        val lifecycle = OverlayOwner()
        val compose = TouchView(service, { x, y -> lastTouch = x to y }) { NovaTheme { OverlayContent(status, prompts, ::stop) } }.apply {
            setViewTreeLifecycleOwner(lifecycle)
            setViewTreeSavedStateRegistryOwner(lifecycle)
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

    private fun stop(why: String) {
        if (isOwnTouch()) caughtOwn = true else onStop(why)
    }

    /** Nova's gesture starts on an exact spot; a finger anywhere else, on Stop above all, is the user's. */
    private fun isOwnTouch(): Boolean {
        val (ownX, ownY) = ownTouch ?: return false
        val (x, y) = lastTouch ?: return false
        return SystemClock.uptimeMillis() < ownUntil && abs(x - ownX) <= SAME_SPOT_PX && abs(y - ownY) <= SAME_SPOT_PX
    }

    /**
     * Lets an injected [gesture] that starts at ([x], [y]) through to the app: the window stops
     * taking touches while it runs. Kept as short as possible, since a real touch in that moment
     * isn't caught. On a busy phone the window can be late to let go; then it catches the gesture
     * itself, the app got nothing, and it is made again.
     */
    suspend fun inject(x: Int, y: Int, gesture: suspend () -> Boolean): Boolean {
        val v = view ?: return gesture()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        quietly { wm.updateViewLayout(v, params) }
        lastTouch = null
        ownTouch = x to y
        ownUntil = Long.MAX_VALUE
        try {
            for (wait in LET_GO_MS) {
                delay(wait)
                caughtOwn = false
                val done = gesture()
                delay(CAUGHT_MS)
                if (!caughtOwn) return done
            }
            return false
        } finally {
            ownUntil = SystemClock.uptimeMillis() + LATE_MS
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (view === v) quietly { wm.updateViewLayout(v, params) }
        }
    }

    /** Hides the card for a screenshot. The window stays, so a touch still stops Nova. */
    suspend fun <T> unseen(block: suspend () -> T): T {
        val v = view ?: return block()
        v.alpha = 0f
        delay(LAYOUT_SETTLE_MS)
        try {
            return block()
        } finally {
            v.alpha = 1f
        }
    }

    /** The overlay's content; tells where each touch starts before the content reacts to it. */
    private class TouchView(
        context: Context, private val onTouch: (Float, Float) -> Unit, private val content: @Composable () -> Unit,
    ) : AbstractComposeView(context) {
        @Composable
        override fun Content() = content()

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouch(event.rawX, event.rawY)
            return super.dispatchTouchEvent(event)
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
        /** How long the window gets to stop taking touches, per try. */
        val LET_GO_MS = longArrayOf(LAYOUT_SETTLE_MS, 200L, 500L)
        /** A caught touch is reported just after the gesture ends. */
        const val CAUGHT_MS = 60L
        /** On a busy phone it can still come after that. */
        const val LATE_MS = 500L
        const val SAME_SPOT_PX = 12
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
                val p = pending
                val listening = p?.listening?.collectAsState()?.value == true
                when (p) {
                    is PendingPrompt.Confirm -> {
                        Text(p.text, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                        if (listening) Text("Listening. Say yes or no, or tap.", style = MaterialTheme.typography.bodySmall, color = Nova.tide)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NovaButton("Yes", { prompts.answer(PromptAnswer.Yes, p.id) }, Modifier.weight(1f), icon = NovaIcons.Check)
                            NovaButton("No", { prompts.answer(PromptAnswer.No, p.id) }, Modifier.weight(1f), tone = Tone.Ghost, icon = NovaIcons.Close)
                        }
                    }
                    is PendingPrompt.Question -> {
                        Text(p.text, style = MaterialTheme.typography.bodyMedium, color = Nova.text)
                        p.options.forEach { option ->
                            NovaButton(option, { prompts.answer(PromptAnswer.Text(option), p.id) }, Modifier.fillMaxWidth(), tone = Tone.Tonal)
                        }
                        Text(
                            if (listening) "Listening. Say your answer." + if (p.options.isEmpty()) "" else " Or tap one."
                            else if (p.options.isEmpty()) "Reply from Nova's notification." else "Tap one, or reply from Nova's notification.",
                            style = MaterialTheme.typography.bodySmall, color = if (listening) Nova.tide else Nova.textDim,
                        )
                    }
                    else -> Text("Touch anywhere else to stop.", style = MaterialTheme.typography.bodySmall, color = Nova.textFaint)
                }
            }
        }
    }
}
