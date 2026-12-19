package com.nova.agent.core

import android.content.Context
import com.nova.agent.agent.ClaudeAgent
import com.nova.agent.apps.InstalledApps
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.audio.MicRouter
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.PlacesSource
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.pipeline.NovaPipeline
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.security.SecretStore
import com.nova.agent.service.NovaNotifications
import com.nova.agent.settings.SettingsRepository
import com.nova.agent.tools.AskUserTool
import com.nova.agent.tools.OpenAppTool
import com.nova.agent.tools.StartNavigationTool
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.voice.speaker.EagleEngine
import com.nova.agent.voice.speaker.EagleSpeakerVerifier
import com.nova.agent.voice.speaker.VoiceCheck
import com.nova.agent.voice.speaker.VoiceEnrollment
import com.nova.agent.voice.speaker.VoiceMic
import com.nova.agent.voice.speaker.VoiceProfileStore
import com.nova.agent.voice.stt.AndroidSpeechToText
import com.nova.agent.voice.tts.TtsSpeaker
import com.nova.agent.voice.whisper.WhisperModelStore
import com.nova.agent.voice.whisper.WhisperSpeechToText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Hand-wired dependency graph (no DI framework). Everything lives for the life of the process;
 * the pipeline is app-scoped so text channels work even when the voice service is off.
 * Later milestones plug in here: Eagle verifier (M2), Whisper STT and its model store (M3).
 */
class AppGraph(context: Context) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val log = EventLog()
    val conversation = ConversationStore()
    val secrets = SecretStore(app)
    val settings = SettingsRepository(app, scope)
    val lockState = LockState(app)
    val notifications = NovaNotifications(app)

    val audioModes = AudioModeManager(app, settings, scope, log)
    val micRouter = MicRouter(app, log)
    val audioFocus = AudioFocusController(app)
    val tts = TtsSpeaker(app, audioFocus, log)

    val installedApps = InstalledApps(app)
    val contacts = ContactsSource(app)
    val places = PlacesSource(settings)

    val policy = ActionPolicy()
    val launcher = ActivityLauncher(app, lockState, notifications, log)
    val tools = ToolRegistry(
        listOf(
            StartNavigationTool(app, launcher),
            OpenAppTool(installedApps, launcher),
            AskUserTool(),
        )
    )
    val executor = ActionExecutor(tools, policy, lockState, log, conversation)
    val agent = ClaudeAgent(secrets, tools, executor, log)

    val voiceprints = VoiceProfileStore(app)
    private val eagle = EagleEngine(app, secrets, log)
    val verifier = EagleSpeakerVerifier(eagle, voiceprints, settings, log)

    val whisperModels = WhisperModelStore(app, scope, log)
    val whisperStt = WhisperSpeechToText(whisperModels, log)

    val pipeline = NovaPipeline(
        context = app,
        scope = scope,
        settings = settings,
        secrets = secrets,
        audioModes = audioModes,
        micRouter = micRouter,
        focus = audioFocus,
        verifier = verifier,
        stt = AndroidSpeechToText(app, log),
        whisperStt = whisperStt,
        tts = tts,
        agent = agent,
        apps = installedApps,
        contacts = contacts,
        places = places,
        lockState = lockState,
        conversation = conversation,
        log = log,
    )

    private val voiceMic = VoiceMic(app, micRouter, audioModes, log)
    val voiceCheck = VoiceCheck(
        store = voiceprints,
        enrollment = VoiceEnrollment(app, secrets, voiceprints, voiceMic, micRouter, audioFocus, log),
        voiceMic = voiceMic,
        verifier = verifier,
        pipeline = pipeline,
        audioModes = audioModes,
        focus = audioFocus,
    )
}
