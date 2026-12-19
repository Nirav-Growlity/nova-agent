package com.nova.agent.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.nova.agent.core.EventLog
import com.nova.agent.settings.ModeOverride
import com.nova.agent.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** What is plugged in right now and which mode Nova is in. */
data class AudioRouteState(
    val mode: AudioMode,
    val autoMode: AudioMode,
    val override: ModeOverride,
    /** Headset mic (BT SCO / LE Audio / wired / USB), if any. */
    val headsetMic: AudioDeviceInfo?,
    /** Headset output, if any (may exist without a mic, e.g. wired headphones). */
    val headsetOutput: AudioDeviceInfo?,
) {
    val headsetName: String? get() = (headsetOutput ?: headsetMic)?.productName?.toString()
    val isBluetoothMic: Boolean get() = headsetMic?.type in BLUETOOTH_MIC_TYPES

    fun describe(): String = buildString {
        append(mode.label)
        if (override != ModeOverride.AUTO) append(" (manual)")
        headsetName?.let { append(" · ").append(it) }
    }

    companion object {
        val BLUETOOTH_MIC_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}

/**
 * Watches audio devices and picks Earphone vs Phone mode. Earphone mode = any headset output
 * connected (Bluetooth A2DP/SCO/LE Audio, wired, USB). The manual override in Settings wins.
 */
class AudioModeManager(
    context: Context,
    private val settings: SettingsRepository,
    scope: CoroutineScope,
    private val log: EventLog,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(compute())
    val state: StateFlow<AudioRouteState> = _state
    val mode: AudioMode get() = _state.value.mode

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh("devices added")
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh("devices removed")
    }

    init {
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        settings.settings.map { it.modeOverride }.distinctUntilChanged()
            .onEach { refresh("override changed") }
            .launchIn(scope)
    }

    fun refresh(reason: String) {
        val previous = _state.value
        val next = compute()
        _state.value = next
        if (previous.mode != next.mode || previous.headsetName != next.headsetName) {
            log.info("Audio mode → ${next.describe()} ($reason)")
        }
    }

    private fun compute(): AudioRouteState {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val headsetMic = HEADSET_MIC_PREFERENCE.firstNotNullOfOrNull { type -> inputs.firstOrNull { it.type == type } }
        val headsetOutput = HEADSET_OUTPUT_PREFERENCE.firstNotNullOfOrNull { type -> outputs.firstOrNull { it.type == type } }
        val auto = if (headsetOutput != null || headsetMic != null) AudioMode.EARPHONE else AudioMode.PHONE
        val override = settings.current.modeOverride
        val mode = when (override) {
            ModeOverride.AUTO -> auto
            ModeOverride.EARPHONE -> AudioMode.EARPHONE
            ModeOverride.PHONE -> AudioMode.PHONE
        }
        return AudioRouteState(mode, auto, override, headsetMic, headsetOutput)
    }

    private companion object {
        val HEADSET_MIC_PREFERENCE = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        val HEADSET_OUTPUT_PREFERENCE = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
