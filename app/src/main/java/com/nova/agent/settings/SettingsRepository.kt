package com.nova.agent.settings

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nova.agent.voice.tts.SpeakingVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

enum class ModeOverride { AUTO, EARPHONE, PHONE }

/**
 * Which mic hears the wake word while in Earphone mode with a Bluetooth headset. The headset mic
 * needs the call link all the time Nova waits, and many earbuds then treat taps as call controls.
 */
enum class EarphoneWakeMic {
    HEADSET, PHONE;

    /** A wired headset has no call link to hold open, so its own mic is always used. */
    fun usesHeadset(bluetooth: Boolean): Boolean = !bluetooth || this == HEADSET
}

/** How SpeechRecognizer gets its audio. */
enum class RecognizerAudio { DIRECT, SHARED }

data class NovaSettings(
    val modeOverride: ModeOverride = ModeOverride.AUTO,
    val earphoneSensitivity: Float = 0.6f,
    val phoneSensitivity: Float = 0.5f,
    val earphoneWakeMic: EarphoneWakeMic = EarphoneWakeMic.PHONE,
    val recognizerAudio: RecognizerAudio = RecognizerAudio.DIRECT,
    val speakTextRepliesInEarphone: Boolean = true,
    val speakTextRepliesInPhone: Boolean = false,
    val phoneTtsVolume: Float = 0.6f,
    /** One place per line: "Home = 12 MG Road, Bengaluru". */
    val savedPlaces: String = "",
    /** Wake word on/off as the user last left it (notification Stop / Settings Start). */
    val listeningEnabled: Boolean = true,
    /** M2: check voice against enrolled voiceprints (only has an effect once one is enrolled). */
    val voiceCheckEnabled: Boolean = true,
    /** Mean voice score below this = someone else, dropped silently. Tune with "Test my voice". */
    val speakerRejectThreshold: Float = 0.3f,
    /** M3: notice whispering (quiet replies, Whisper transcription, simple actions unless verified). */
    val whisperDetection: Boolean = true,
    /** Who speaks once the speaking voice is downloaded; Android's voice until then. */
    val speakingVoice: SpeakingVoice = SpeakingVoice.F1,
    /** Claude may search the web for current facts. Each search costs a little on the user's key. */
    val liveAnswers: Boolean = true,
    /** With earphones: talking while Nova speaks stops it and it listens (NovaPipeline.onTalkOver). */
    val talkOver: Boolean = true,
)

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context, scope: CoroutineScope) {

    val settings: StateFlow<NovaSettings> = context.settingsDataStore.data
        .map(::toSettings)
        .stateIn(scope, SharingStarted.Eagerly, NovaSettings())

    val current: NovaSettings get() = settings.value

    suspend fun update(transform: (NovaSettings) -> NovaSettings) {
        context.settingsDataStore.edit { prefs ->
            val next = transform(toSettings(prefs))
            prefs[MODE] = next.modeOverride.name
            prefs[EAR_SENS] = next.earphoneSensitivity
            prefs[PHONE_SENS] = next.phoneSensitivity
            prefs[EAR_WAKE_MIC] = next.earphoneWakeMic.name
            prefs[RECOGNIZER_AUDIO] = next.recognizerAudio.name
            prefs[SPEAK_EAR] = next.speakTextRepliesInEarphone
            prefs[SPEAK_PHONE] = next.speakTextRepliesInPhone
            prefs[PHONE_VOLUME] = next.phoneTtsVolume
            prefs[PLACES] = next.savedPlaces
            prefs[LISTENING] = next.listeningEnabled
            prefs[VOICE_CHECK] = next.voiceCheckEnabled
            prefs[REJECT_BELOW] = next.speakerRejectThreshold
            prefs[WHISPER_DETECTION] = next.whisperDetection
            prefs[SPEAKING_VOICE] = next.speakingVoice.name
            prefs[LIVE_ANSWERS] = next.liveAnswers
            prefs[TALK_OVER] = next.talkOver
        }
    }

    private fun toSettings(p: Preferences) = NovaSettings(
        modeOverride = enumOr(p[MODE], ModeOverride.AUTO),
        earphoneSensitivity = p[EAR_SENS] ?: 0.6f,
        phoneSensitivity = p[PHONE_SENS] ?: 0.5f,
        earphoneWakeMic = enumOr(p[EAR_WAKE_MIC], EarphoneWakeMic.PHONE),
        recognizerAudio = enumOr(p[RECOGNIZER_AUDIO], RecognizerAudio.DIRECT),
        speakTextRepliesInEarphone = p[SPEAK_EAR] ?: true,
        speakTextRepliesInPhone = p[SPEAK_PHONE] ?: false,
        phoneTtsVolume = p[PHONE_VOLUME] ?: 0.6f,
        savedPlaces = p[PLACES] ?: "",
        listeningEnabled = p[LISTENING] ?: true,
        voiceCheckEnabled = p[VOICE_CHECK] ?: true,
        speakerRejectThreshold = p[REJECT_BELOW] ?: 0.3f,
        whisperDetection = p[WHISPER_DETECTION] ?: true,
        speakingVoice = enumOr(p[SPEAKING_VOICE], SpeakingVoice.F1),
        liveAnswers = p[LIVE_ANSWERS] ?: true,
        talkOver = p[TALK_OVER] ?: true,
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default

    private companion object {
        val MODE = stringPreferencesKey("mode_override")
        // Not Porcupine's "earphone_sensitivity" and "phone_sensitivity": another scale.
        val EAR_SENS = floatPreferencesKey("wake_sensitivity_earphone")
        val PHONE_SENS = floatPreferencesKey("wake_sensitivity_phone")
        // Not "earphone_wake_mic": every save wrote its old default (HEADSET), which broke earbud taps.
        val EAR_WAKE_MIC = stringPreferencesKey("bluetooth_wake_mic")
        val RECOGNIZER_AUDIO = stringPreferencesKey("recognizer_audio")
        val SPEAK_EAR = booleanPreferencesKey("speak_text_earphone")
        val SPEAK_PHONE = booleanPreferencesKey("speak_text_phone")
        val PHONE_VOLUME = floatPreferencesKey("phone_tts_volume")
        val PLACES = stringPreferencesKey("saved_places")
        val LISTENING = booleanPreferencesKey("listening_enabled")
        val VOICE_CHECK = booleanPreferencesKey("voice_check_enabled")
        val REJECT_BELOW = floatPreferencesKey("voice_reject_below") // not Eagle's "speaker_reject_threshold": another scale
        val WHISPER_DETECTION = booleanPreferencesKey("whisper_detection")
        val SPEAKING_VOICE = stringPreferencesKey("speaking_voice")
        val LIVE_ANSWERS = booleanPreferencesKey("live_answers")
        val TALK_OVER = booleanPreferencesKey("talk_over")
    }
}
