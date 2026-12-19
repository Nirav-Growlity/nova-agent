package com.nova.agent.voice.speaker

import android.content.Context
import android.media.AudioManager
import com.nova.agent.audio.AudioCapture
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.audio.MicRouter
import com.nova.agent.core.EventLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * Opens a recording on a specific mic for enrollment and the voice test, through the same path
 * the pipeline uses at runtime (VOICE_RECOGNITION, NS/AEC on the phone mic, the Bluetooth voice
 * link for earphones), so a voiceprint matches what Nova will hear later.
 *
 * It then checks where the audio really comes from. MicRouter carries on if the Bluetooth link is
 * slow, which is fine for a command but would silently build an "earphone" voiceprint from the
 * phone mic.
 */
class VoiceMic(
    context: Context,
    private val micRouter: MicRouter,
    private val audioModes: AudioModeManager,
    private val log: EventLog,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    sealed class Opened {
        data class Ok(val capture: AudioCapture) : Opened()
        data class Failed(val message: String) : Opened()
    }

    /** Frames arrive on the mic thread, and only after the route has been confirmed and settled. */
    suspend fun open(mic: MicKind, sampleRate: Int, frameLength: Int, onFrame: (ShortArray) -> Unit): Opened {
        val preferred = when (mic) {
            MicKind.HEADSET -> {
                val route = audioModes.state.value
                if (route.headsetMic == null) return Opened.Failed("Connect your earphones first.")
                micRouter.useHeadsetMic(route) ?: return Opened.Failed("Couldn't switch to the earphone mic.")
            }
            MicKind.PHONE -> {
                micRouter.releaseHeadsetLink()
                micRouter.builtInMic()
            }
        }
        val ready = AtomicBoolean(false)
        val capture = AudioCapture(audioManager, log)
        try {
            capture.start(AudioCapture.Config(sampleRate, frameLength, preferred, useEffects = mic == MicKind.PHONE)) {
                if (ready.get()) onFrame(it)
            }
        } catch (e: Exception) {
            return Opened.Failed("The microphone isn't available (${e.message}).")
        }
        // Drop the first moments: route switching and effect start-up produce clicks and silence.
        try {
            delay(SETTLE_MS)
        } catch (e: kotlinx.coroutines.CancellationException) {
            capture.stop()
            throw e
        }
        val routedType = capture.routedDeviceType
        val actual = MicKind.ofDeviceType(routedType)
        if (actual != mic || (mic == MicKind.HEADSET && routedType == null)) {
            capture.stop()
            return Opened.Failed("Recording came from the ${actual.label}, not the ${mic.label}. Check your earphones and try again.")
        }
        ready.set(true)
        return Opened.Ok(capture)
    }

    private companion object {
        const val SETTLE_MS = 450L
    }
}
