package com.nova.agent.tools

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import kotlin.math.max
import kotlin.math.roundToInt

/** The flashlight. Needs no camera permission. SAFE. */
class TorchTool(private val context: Context) : NovaTool {
    override val name = "torch"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Turn the phone's torch (flashlight) on or off.",
        ToolSchema.boolean("on", "true to turn it on, false to turn it off."),
        strict = false,
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val on = input.boolean("on") ?: return ToolPlan.Answer(ToolOutcome("on must be true or false", isError = true))
        val word = if (on) "on" else "off"
        return ToolPlan.Action(ActionRequest(name, tier, "turn the torch $word"), cancelWindowAnnouncement = null) {
            val cameras = context.getSystemService(CameraManager::class.java)
            try {
                val id = cameras.cameraIdList.firstOrNull {
                    val c = cameras.getCameraCharacteristics(it)
                    c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: return@Action failed("This phone has no torch.")
                cameras.setTorchMode(id, on)
                ToolOutcome("The torch is $word. Reply with a word or two.", userSummary = "Torch $word.")
            } catch (_: CameraAccessException) {
                failed("The torch isn't available while another app uses the camera.")
            }
        }
    }
}

/** Media or ring volume. SAFE. */
class SetVolumeTool(context: Context) : NovaTool {
    private val audio = context.getSystemService(AudioManager::class.java)

    override val name = "set_volume"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Change how loud the phone is: media (music, videos and Nova's own voice) or ring (calls and notifications).",
        ToolSchema.enum("kind", "media unless the user means the ringtone or notifications.", listOf(MEDIA, RING)),
        ToolSchema.enum("action", "set to a percentage, a bit up or down, mute or unmute.", VolumeSteps.ACTIONS),
        ToolSchema.integer("percent", "0-100, only for set. Otherwise 0."),
        strict = false,
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val kind = input.string("kind")?.takeIf { it == MEDIA || it == RING } ?: return no("kind must be media or ring")
        val action = input.string("action")?.takeIf { it in VolumeSteps.ACTIONS } ?: return no("action must be one of ${VolumeSteps.ACTIONS}")
        val percent = input.int("percent")
        if (action == VolumeSteps.SET && percent !in 0..100) return no("percent must be 0-100")
        val what = if (kind == MEDIA) "media volume" else "ring volume"
        val summary = when (action) {
            VolumeSteps.SET -> "set the $what to $percent%"
            VolumeSteps.UP, VolumeSteps.DOWN -> "turn the $what $action"
            else -> "$action the $what"
        }
        return ToolPlan.Action(ActionRequest(name, tier, summary), cancelWindowAnnouncement = null) {
            if (audio.isVolumeFixed) return@Action failed("This audio output doesn't let me change the volume.")
            val stream = if (kind == MEDIA) AudioManager.STREAM_MUSIC else AudioManager.STREAM_RING
            val target = try {
                apply(stream, action, percent ?: 0)
            } catch (_: SecurityException) {
                return@Action failed("Android doesn't let me change that while Do Not Disturb is involved.")
            }
            val now = if (audio.isStreamMute(stream)) 0 else VolumeSteps.percent(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream))
            if (target != null && target > 0 && audio.isStreamMute(stream)) {
                return@Action failed("The $what is still muted, maybe by silent mode or Do Not Disturb.")
            }
            if (kind == MEDIA && VolumeSteps.heldBack(action, target, audio.getStreamVolume(stream))) {
                // With earphones that is Android's safe-listening limit. The user lifts it, not Nova.
                return@Action failed(
                    if (onEarphones()) "Your phone is holding the volume at $now% to protect your hearing. Accept the alert on the screen if you want it louder."
                    else "Your phone stopped the volume at $now%.",
                )
            }
            val note = if (kind == MEDIA && now == 0) " The user won't hear Nova's spoken replies either until it is turned up." else ""
            ToolOutcome("The $what is now $now%.$note Reply with a word or two.", userSummary = "The $what is now $now%.")
        }
    }

    private fun onEarphones() = audio.getAudioDevicesForAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(),
    ).any { it.type in EARPHONES }

    /** The volume step asked for, or null for mute and unmute. */
    private fun apply(stream: Int, action: String, percent: Int): Int? {
        when (action) {
            VolumeSteps.MUTE -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
            VolumeSteps.UNMUTE -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            else -> {
                val target = VolumeSteps.target(
                    action, percent, audio.getStreamVolume(stream), audio.getStreamMinVolume(stream), audio.getStreamMaxVolume(stream),
                )
                if (target > 0 && audio.isStreamMute(stream)) audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                audio.setStreamVolume(stream, target, 0)
                return target
            }
        }
        return null
    }

    private fun no(why: String) = ToolPlan.Answer(ToolOutcome(why, isError = true))

    private companion object {
        const val MEDIA = "media"
        const val RING = "ring"
        val EARPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}

private fun failed(message: String) = ToolOutcome("Not done. Tell the user: \"$message\"", isError = true, userSummary = message)

/** Percentages to the phone's volume steps and back. Pure, unit-tested. */
object VolumeSteps {
    const val SET = "set"
    const val UP = "up"
    const val DOWN = "down"
    const val MUTE = "mute"
    const val UNMUTE = "unmute"
    val ACTIONS = listOf(SET, UP, DOWN, MUTE, UNMUTE)

    /** "Louder" moves by about this share of the range, and always by at least one step. */
    private const val NUDGE = 0.15

    fun target(action: String, percent: Int, current: Int, min: Int, max: Int): Int {
        val nudge = max(1, (max * NUDGE).roundToInt())
        val wanted = when (action) {
            UP -> current + nudge
            DOWN -> current - nudge
            // 1% must not round down to silence.
            else -> (max * percent / 100.0).roundToInt().coerceAtLeast(if (percent > 0) 1 else 0)
        }
        return wanted.coerceIn(min, max)
    }

    /** Android left the volume below what was asked for, without an error. */
    fun heldBack(action: String, target: Int?, now: Int): Boolean =
        target != null && action != DOWN && now < target

    fun percent(volume: Int, max: Int): Int = if (max <= 0) 0 else (volume * 100.0 / max).roundToInt()
}
