package com.nova.agent.core

/** Where a request came from. Voice and text share the same Agent and ActionPolicy. */
enum class InputChannel(val label: String, val isVoice: Boolean) {
    VOICE_WAKE_WORD("wake word", true),
    VOICE_PUSH_TO_TALK("push-to-talk", true),
    /** Long-press on the earbud / headset button (M3 silent trigger). */
    VOICE_MEDIA_BUTTON("media button", true),
    /** The assistant gesture, while Nova is the default digital assistant (M6, optional). */
    VOICE_ASSISTANT("assistant gesture", true),
    VOICE_FOLLOW_UP("follow-up", true),
    CHAT("chat screen", false),
    WIDGET_TEXT("widget", false),
    NOTIFICATION_REPLY("notification reply", false),
    QS_TILE_TEXT("quick settings tile", false),
    SHARE("share", false);

    val isText: Boolean get() = !isVoice
}
