package com.nova.agent.voice.speaker

import android.media.AudioDeviceInfo

/** Which microphone captured a piece of audio. Voiceprints only compare against the same mic. */
enum class MicKind(val label: String) {
    PHONE("phone mic"),
    HEADSET("earphone mic");

    companion object {
        private val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )

        /** [deviceType] is an AudioDeviceInfo.TYPE_* value, or null when the route is unknown. */
        fun ofDeviceType(deviceType: Int?): MicKind = if (deviceType in HEADSET_TYPES) HEADSET else PHONE
    }
}

enum class VoiceStyle { NORMAL, WHISPER }

/** Picovoice error messages go to the Debug log; make sure the AccessKey never does. */
internal fun redact(message: String?, accessKey: String): String =
    message.orEmpty().let { if (accessKey.isNotEmpty()) it.replace(accessKey, "[AccessKey]") else it }

/**
 * One voiceprint per mic × speaking style. A Bluetooth call-profile mic and the phone mic hear
 * a voice very differently, and a whisper has no voicing at all, so one print can't cover all four.
 */
enum class VoiceProfileKind(
    val mic: MicKind,
    val style: VoiceStyle,
    val title: String,
    val instruction: String,
) {
    PHONE_NORMAL(MicKind.PHONE, VoiceStyle.NORMAL, "Phone mic · normal voice",
        "Hold the phone about 30 cm away and read the sentences in your normal voice."),
    PHONE_WHISPER(MicKind.PHONE, VoiceStyle.WHISPER, "Phone mic · whisper",
        "Hold the phone close and whisper the sentences clearly."),
    HEADSET_NORMAL(MicKind.HEADSET, VoiceStyle.NORMAL, "Earphone mic · normal voice",
        "Wear your earphones and read the sentences in your normal voice."),
    HEADSET_WHISPER(MicKind.HEADSET, VoiceStyle.WHISPER, "Earphone mic · whisper",
        "Wear your earphones and whisper the sentences clearly.");

    val fileName: String get() = "${name.lowercase()}.bin"

    companion object {
        fun forMic(mic: MicKind): List<VoiceProfileKind> = entries.filter { it.mic == mic }
    }
}
