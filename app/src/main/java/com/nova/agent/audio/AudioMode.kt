package com.nova.agent.audio

enum class AudioMode(val label: String) {
    /** Bluetooth or wired headset connected: headset mic, replies in the earphones. */
    EARPHONE("Earphone"),

    /** No headset: phone mic, replies through the speaker, stricter privacy. */
    PHONE("Phone"),
}
