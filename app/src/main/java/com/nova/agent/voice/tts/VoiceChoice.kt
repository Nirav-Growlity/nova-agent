package com.nova.agent.voice.tts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Who says the next reply. */
enum class VoiceEngine { NOVA, ANDROID }

/**
 * Decides between the downloaded voice and Android's, so Nova is never silent. Only a voice that
 * really fails counts, never a slow one. Two failed replies in a row rest it for [REST_MS], or until
 * [reset] (another voice picked, a sample played). Pure and unit-tested.
 */
class VoiceChoice(private val now: () -> Long) {
    private var troubles = 0
    private var restingSince = 0L

    private val _resting = MutableStateFlow(false)
    val resting: StateFlow<Boolean> = _resting

    @Synchronized
    fun next(picked: SpeakingVoice, modelReady: Boolean): VoiceEngine {
        // One failure left before it rests again.
        if (_resting.value && now() - restingSince >= REST_MS) count(MAX_TROUBLES - 1)
        return if (picked.sid == null || !modelReady || _resting.value) VoiceEngine.ANDROID else VoiceEngine.NOVA
    }

    fun worked() = count(0)
    fun trouble() = count(troubles + 1)
    fun reset() = count(0)

    @Synchronized
    private fun count(n: Int) {
        troubles = n
        restingSince = now()
        _resting.value = n >= MAX_TROUBLES
    }

    companion object {
        const val MAX_TROUBLES = 2
        const val REST_MS = 10 * 60_000L
    }
}

/** The parts of [android.speech.tts.Voice] that matter for choosing one. */
data class InstalledVoice(
    val name: String,
    val language: String,
    val country: String,
    val quality: Int,
    val needsNetwork: Boolean,
    val installed: Boolean,
)

/** Picks Android's best English voice that works offline. Pure and unit-tested. */
object AndroidVoicePick {
    private val COUNTRIES = listOf("US", "IN", "GB")

    /**
     * Highest quality wins; at equal quality the engine's own default ([current]), then US, Indian
     * and British English. Network voices are left out: they'd send every reply to a server and
     * go silent offline. Null = nothing better known, keep the engine's default.
     */
    fun best(voices: List<InstalledVoice>, current: String?): String? = voices
        .filter { it.installed && !it.needsNetwork && it.language in ENGLISH }
        .minWithOrNull(
            compareByDescending<InstalledVoice> { it.quality }
                .thenBy { it.name != current }
                .thenBy { v -> COUNTRIES.indexOf(v.country).let { if (it < 0) COUNTRIES.size else it } }
                .thenBy { it.name },
        )?.name

    /** Engines report ISO 639-1 or 639-2 codes. */
    private val ENGLISH = setOf("en", "eng")
}
