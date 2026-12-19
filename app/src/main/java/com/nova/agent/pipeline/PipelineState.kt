package com.nova.agent.pipeline

/**
 * The one state machine for voice and text.
 *
 *   IDLE_LISTENING ─wake─▶ VERIFYING ─owner─▶ TRANSCRIBING ─▶ THINKING ⇄ ACTING
 *                                                              │
 *                                       SPEAKING ◀─────────────┘
 *                                          │ question? ─▶ FOLLOW_UP (≈8 s, no wake word) ─▶ THINKING
 *                                          └──────────────▶ IDLE_LISTENING
 *   Text input enters at THINKING. Push-to-talk enters at TRANSCRIBING.
 *   ENROLLING = the Voice tab holds the mic (voiceprint or voice test).
 *   STOPPED = wake word off (service not running or no Picovoice key); text still works.
 */
enum class PipelineState(val label: String) {
    STOPPED("Wake word off"),
    IDLE_LISTENING("Listening for wake word"),
    VERIFYING("Checking voice"),
    TRANSCRIBING("Listening…"),
    THINKING("Thinking…"),
    ACTING("Working…"),
    SPEAKING("Speaking"),
    FOLLOW_UP("Waiting for your answer"),
    /** Voice tab is recording a voiceprint or a voice test; other triggers wait or are refused. */
    ENROLLING("Recording your voice");

    val isBusy: Boolean get() = this != STOPPED && this != IDLE_LISTENING
}
