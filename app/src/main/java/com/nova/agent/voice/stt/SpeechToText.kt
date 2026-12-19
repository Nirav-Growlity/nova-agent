package com.nova.agent.voice.stt

import android.os.ParcelFileDescriptor

data class Hypothesis(val text: String, val confidence: Float?)

data class SttRequest(
    val language: String = "en-IN",
    val maxResults: Int = 5,
    /** Contacts, app labels and place names to bias recognition toward. */
    val biasing: List<String> = emptyList(),
    /** Give up if the user hasn't started speaking within this time. */
    val noSpeechTimeoutMs: Long = 6_000,
    /** SHARED mode: PCM16 mono audio from Nova's own mic instead of the recognizer opening it. */
    val audioSource: ParcelFileDescriptor? = null,
    val audioSampleRate: Int = 16_000,
)

sealed class SttResult {
    data class Heard(val hypotheses: List<Hypothesis>, val engine: String) : SttResult()
    data object NoSpeech : SttResult()
    data class Failed(val message: String) : SttResult()
}

/** Speech-to-text seam. M1: Android SpeechRecognizer. M3 adds an on-device Whisper engine. */
interface SpeechToText {
    val name: String
    suspend fun listen(request: SttRequest, onPartial: (String) -> Unit = {}): SttResult
}
