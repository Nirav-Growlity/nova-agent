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
    /** Record-first (whisper mode): the finished utterance, raw PCM16. Engines that need it say so. */
    val clip: ShortArray? = null,
)

sealed class SttResult {
    data class Heard(val hypotheses: List<Hypothesis>, val engine: String) : SttResult()
    data object NoSpeech : SttResult()
    /** Someone did speak, but no words came out of it. */
    data object NoWords : SttResult()
    /** [spoke]: someone had begun to speak by then. */
    data class Failed(val message: String, val spoke: Boolean = false) : SttResult()
}

/** Speech-to-text seam: Android SpeechRecognizer (M1) and on-device Whisper for whispers (M3). */
interface SpeechToText {
    val name: String
    suspend fun listen(request: SttRequest, onPartial: (String) -> Unit = {}): SttResult
}
