package com.nova.agent.voice.speaker

import ai.picovoice.eagle.EagleProfile
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.settings.SettingsRepository

/**
 * Picovoice Eagle behind [SpeakerVerifier].
 *
 * Only voiceprints recorded on the same mic as the audio are compared (a headset print against
 * phone-mic audio would just add noise, and fewer candidates means fewer chances for someone
 * else to match one by luck). Anything that stops a real check, such as missing or unreadable
 * voiceprints or Eagle failing to start, gives an *unverified* result: allowed, SAFE only.
 * Only an actual low score from Eagle rejects.
 */
class EagleSpeakerVerifier(
    private val engine: EagleEngine,
    private val store: VoiceProfileStore,
    private val settings: SettingsRepository,
    private val log: EventLog,
) : SpeakerVerifier {

    override val isActive: Boolean
        get() = settings.current.voiceCheckEnabled && store.enrolled.value.isNotEmpty()

    override suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck {
        if (!isActive) return SpeakerCheck.assumedOwner(if (store.enrolled.value.isEmpty()) "voice check: not enrolled" else "voice check off")
        return check(audio, sampleRate, mic, segment)
    }

    /** The real check, even while voice check is switched off (the Voice tab test uses this). */
    suspend fun check(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck {
        val check = when (val scored = score(audio, sampleRate, mic, segment)) {
            is Scored.Failed -> SpeakerCheck.unverified(scored.reason)
            is Scored.Done -> {
                val summary = SpeakerScoring.summarize(scored.perWindow)
                SpeakerScoring.decide(
                    summary = summary,
                    rejectBelow = settings.current.speakerRejectThreshold,
                    whisper = summary != null && scored.kinds[summary.bestProfile].style == VoiceStyle.WHISPER,
                    engine = "eagle",
                )
            }
        }
        log.add(
            NovaEvent.Speaker(
                segment = segment.name.lowercase(),
                mic = mic.label,
                score = check.score,
                confidence = check.confidence,
                decision = when {
                    !check.accepted -> "rejected"
                    !check.scored -> "unverified (SAFE only)"
                    else -> "accepted"
                },
                detail = check.engine + if (check.whisperProfile) ", whisper voiceprint" else "",
            )
        )
        return check
    }

    /** True if [kind] can't be used: unreadable, or made by another major Eagle version. */
    suspend fun needsReenroll(kind: VoiceProfileKind): Boolean = when (val loaded = store.load(kind)) {
        null -> false
        is VoiceProfileStore.Loaded.Unreadable -> true
        is VoiceProfileStore.Loaded.Ok -> when (val r = engine.use { VoiceprintFormat.compatible(loaded.print.eagleVersion, it.version) }) {
            is EagleEngine.Result.Ok -> !r.value
            is EagleEngine.Result.Unavailable -> false // can't tell without Eagle; runtime treats it as unverified
        }
    }

    /** Settings "Test my voice": the mean score against each voiceprint for this mic. */
    suspend fun inspect(audio: ShortArray, mic: MicKind): Map<VoiceProfileKind, Float?>? =
        when (val scored = score(audio, SAMPLE_RATE, mic, SpeechSegment.UTTERANCE)) {
            is Scored.Failed -> null
            is Scored.Done -> scored.kinds.indices.associate { p ->
                val values = scored.perWindow.mapNotNull { it?.getOrNull(p) }
                scored.kinds[p] to values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
            }
        }

    private sealed class Scored {
        data class Done(val kinds: List<VoiceProfileKind>, val perWindow: List<FloatArray?>) : Scored()
        data class Failed(val reason: String) : Scored()
    }

    private suspend fun score(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): Scored {
        if (sampleRate != SAMPLE_RATE) return Scored.Failed("eagle: audio is $sampleRate Hz, needs $SAMPLE_RATE")
        val wanted = VoiceProfileKind.forMic(mic).filter { it in store.enrolled.value }
        if (wanted.isEmpty()) return Scored.Failed("eagle: no ${mic.label} voiceprint yet")
        val loaded = wanted.mapNotNull { store.load(it) }
        loaded.filterIsInstance<VoiceProfileStore.Loaded.Unreadable>().forEach {
            log.error("Voiceprint ${it.kind.title} can't be read (${it.reason}); re-enroll it")
        }
        val prints = loaded.filterIsInstance<VoiceProfileStore.Loaded.Ok>()
        if (prints.isEmpty()) return Scored.Failed("eagle: ${mic.label} voiceprints need re-enrolling")

        val result = engine.use { eagle ->
            val usable = prints.filter { VoiceprintFormat.compatible(it.print.eagleVersion, eagle.version) }
            if (usable.isEmpty()) return@use null
            val window = maxOf(eagle.minProcessSamples, WINDOW_SAMPLES)
            val windows = when (segment) {
                SpeechSegment.WAKE_WORD -> listOfNotNull(SpeakerScoring.trailingWindow(audio, window))
                SpeechSegment.UTTERANCE -> SpeakerScoring.windows(audio, window, window / 2)
            }.ifEmpty { if (audio.size >= eagle.minProcessSamples) listOf(audio) else emptyList() }
            val profiles = mutableListOf<EagleProfile>()
            try {
                usable.forEach { profiles += EagleProfile(it.print.profile) }
                val array = profiles.toTypedArray()
                usable.map { it.kind } to windows.map { eagle.process(it, array) }
            } finally {
                profiles.forEach { it.delete() }
            }
        }
        return when (result) {
            is EagleEngine.Result.Unavailable -> Scored.Failed("eagle unavailable: ${result.reason}")
            is EagleEngine.Result.Ok -> result.value?.let { (kinds, perWindow) -> Scored.Done(kinds, perWindow) }
                ?: Scored.Failed("eagle: ${mic.label} voiceprints are from an older Eagle; re-enroll")
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        /** ~1.5 s: long enough for Eagle to judge, short enough to isolate the wake phrase. */
        const val WINDOW_SAMPLES = 24_000
    }
}
