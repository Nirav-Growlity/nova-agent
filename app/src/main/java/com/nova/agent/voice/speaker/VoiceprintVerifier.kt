package com.nova.agent.voice.speaker

import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import com.nova.agent.settings.SettingsRepository

/**
 * The on-device voice check behind [SpeakerVerifier].
 *
 * Only voiceprints recorded on the same mic as the audio are compared (a headset print against
 * phone-mic audio would just add noise, and fewer candidates means fewer chances for someone
 * else to match one by luck). Anything that stops a real check, such as missing, unreadable or
 * outdated voiceprints or the model failing to load, gives an *unverified* result: allowed, SAFE
 * only. Only an actual low score rejects.
 */
class VoiceprintVerifier(
    private val model: SpeakerModel,
    private val store: VoiceProfileStore,
    private val settings: SettingsRepository,
    private val log: EventLog,
) : SpeakerVerifier {

    override val isActive: Boolean
        get() = settings.current.voiceCheckEnabled && store.enrolled.value.isNotEmpty()

    override suspend fun warmUp() { if (isActive) model.warmUp() }

    override suspend fun verify(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck {
        if (!isActive) return SpeakerCheck.assumedOwner(if (store.enrolled.value.isEmpty()) "voice check: not enrolled" else "voice check off")
        return check(audio, sampleRate, mic, segment)
    }

    /** The real check, even while voice check is switched off (the Voice tab test uses this). */
    suspend fun check(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): SpeakerCheck =
        decide(score(audio, sampleRate, mic, segment), mic, segment)

    /** Settings "Test my voice": the check, and the mean score against each voiceprint for this mic. */
    suspend fun inspect(audio: ShortArray, mic: MicKind): Pair<SpeakerCheck, Map<VoiceProfileKind, Float?>>? {
        val scored = score(audio, SpeakerModel.SAMPLE_RATE, mic, SpeechSegment.UTTERANCE)
        if (scored !is VoiceMatcher.Scored.Done) return null
        val perKind = scored.kinds.indices.associate { p ->
            val values = scored.perWindow.mapNotNull { it?.getOrNull(p) }
            scored.kinds[p] to values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        }
        return decide(scored, mic, SpeechSegment.UTTERANCE) to perKind
    }

    /** True if [kind] can't be used: unreadable, made by Eagle, or by another version of the model. */
    suspend fun needsReenroll(kind: VoiceProfileKind): Boolean = when (val loaded = store.load(kind)) {
        null -> false
        is VoiceProfileStore.Loaded.Unreadable -> true
        is VoiceProfileStore.Loaded.Ok -> !VoiceprintFormat.compatible(loaded.print, SpeakerModel.MODEL_ID)
    }

    private fun decide(scored: VoiceMatcher.Scored, mic: MicKind, segment: SpeechSegment): SpeakerCheck {
        val check = when (scored) {
            is VoiceMatcher.Scored.Failed -> SpeakerCheck.unverified("$ENGINE: ${scored.reason}")
            is VoiceMatcher.Scored.Done -> {
                val summary = SpeakerScoring.summarize(scored.perWindow)
                SpeakerScoring.decide(
                    summary = summary,
                    rejectBelow = settings.current.speakerRejectThreshold,
                    whisper = summary != null && scored.kinds[summary.bestProfile].style == VoiceStyle.WHISPER,
                    engine = ENGINE,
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

    private suspend fun score(audio: ShortArray, sampleRate: Int, mic: MicKind, segment: SpeechSegment): VoiceMatcher.Scored {
        if (sampleRate != SpeakerModel.SAMPLE_RATE) return VoiceMatcher.Scored.Failed("audio is $sampleRate Hz, needs ${SpeakerModel.SAMPLE_RATE}")
        val wanted = VoiceProfileKind.forMic(mic).filter { it in store.enrolled.value }
        if (wanted.isEmpty()) return VoiceMatcher.Scored.Failed("no ${mic.label} voiceprint yet")
        val loaded = wanted.mapNotNull { store.load(it) }
        loaded.filterIsInstance<VoiceProfileStore.Loaded.Unreadable>().forEach {
            log.error("Voiceprint ${it.kind.title} can't be used (${it.reason}); re-enroll it")
        }
        val prints = loaded.filterIsInstance<VoiceProfileStore.Loaded.Ok>()
        if (prints.isEmpty()) return VoiceMatcher.Scored.Failed("${mic.label} voiceprints need re-enrolling")
        return when (val result = model.use { VoiceMatcher.score(audio, segment, prints, it) }) {
            is SpeakerModel.Result.Ok -> result.value
            is SpeakerModel.Result.Unavailable -> VoiceMatcher.Scored.Failed("unavailable: ${result.reason}")
        }
    }

    private companion object {
        const val ENGINE = "voice check"
    }
}
