package com.nova.agent.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.core.quietly
import kotlinx.coroutines.delay

/**
 * Chooses the mic for each listening phase and drives AudioManager.setCommunicationDevice.
 *
 * Bluetooth headsets only expose their mic over the SCO/LE-Audio voice link. Turning that link
 * on switches the headset from A2DP (music quality) to the call profile, so we only hold it
 * while we need the headset mic, and we release it before speaking in Phone-mic setups so any
 * music goes back to full quality. Wired headsets need no link; we just prefer the device.
 */
class MicRouter(context: Context, private val log: EventLog) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var linkedDevice: AudioDeviceInfo? = null

    /** Returns the device to prefer on AudioRecord, or null for the built-in mic. */
    suspend fun useHeadsetMic(route: AudioRouteState): AudioDeviceInfo? {
        val mic = route.headsetMic
        if (mic == null || !route.isBluetoothMic) {
            releaseHeadsetLink() // left from Bluetooth earphones that are gone or no longer in use
            return mic
        }
        // setCommunicationDevice only accepts *output* devices from availableCommunicationDevices;
        // [mic] is the input side of the same headset, so find its matching sink.
        val sink = audioManager.availableCommunicationDevices.firstOrNull {
            it.type == mic.type && it.address == mic.address
        } ?: audioManager.availableCommunicationDevices.firstOrNull { it.type == mic.type }
        if (sink == null) {
            log.add(NovaEvent.AudioRoute("phone mic", "-", "no communication device for ${mic.productName}"))
            return null
        }
        if (linkedDevice?.id != sink.id) {
            val ok = runCatching { audioManager.setCommunicationDevice(sink) }.getOrDefault(false)
            if (!ok) {
                log.add(NovaEvent.AudioRoute("phone mic", "-", "setCommunicationDevice(${sink.productName}) refused"))
                return null
            }
            linkedDevice = sink
            // The SCO link takes ~0.5–1.5 s to come up; audio captured before that is silence.
            waitForCommunicationDevice(sink)
        }
        return mic
    }

    /** The phone's own mic, to pin phone-mic recordings even while a wired headset is plugged in. */
    fun builtInMic(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    fun releaseHeadsetLink() {
        if (linkedDevice != null) {
            quietly { audioManager.clearCommunicationDevice() }
            linkedDevice = null
        }
    }

    val isHeadsetLinked: Boolean get() = linkedDevice != null

    /**
     * The earphones' mic, if Nova can hear it right now without changing anything: a wired one, or a
     * Bluetooth one whose voice link is really up. Nova's voice then plays in the ears, so the mic
     * hears the user and not the reply.
     */
    fun liveHeadsetMic(route: AudioRouteState): AudioDeviceInfo? = when {
        route.mode != AudioMode.EARPHONE -> null
        !route.isBluetoothMic -> route.headsetMic
        linkedDevice != null && audioManager.communicationDevice?.id == linkedDevice?.id -> route.headsetMic
        else -> null
    }

    fun describeInput(preferred: AudioDeviceInfo?): String =
        preferred?.let { "${typeName(it.type)} (${it.productName})" } ?: "built-in mic"

    fun describeOutput(route: AudioRouteState): String = when {
        linkedDevice != null -> "${typeName(linkedDevice!!.type)} (${linkedDevice!!.productName})"
        route.headsetOutput != null -> "${typeName(route.headsetOutput.type)} (${route.headsetOutput.productName})"
        else -> "phone speaker"
    }

    private suspend fun waitForCommunicationDevice(target: AudioDeviceInfo) {
        repeat(20) {
            if (audioManager.communicationDevice?.id == target.id) {
                delay(250) // the device is selected slightly before audio actually flows
                return
            }
            delay(100)
        }
        log.info("Bluetooth voice link slow to start; continuing anyway")
    }

    companion object {
        fun typeName(type: Int): String = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "built-in mic"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE Audio"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "phone speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
            else -> "device type $type"
        }
    }
}
