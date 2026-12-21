package com.nova.agent.core

import android.content.Context
import com.nova.agent.agent.ClaudeAgent
import com.nova.agent.agent.ClaudeClients
import com.nova.agent.apps.InstalledApps
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.audio.MicRouter
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.CorrectionStore
import com.nova.agent.context.MemoryStore
import com.nova.agent.context.NotificationsSource
import com.nova.agent.context.PlacesSource
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.exec.LaunchAcks
import com.nova.agent.exec.Telephony
import com.nova.agent.pipeline.NovaPipeline
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.screen.ScreenAgent
import com.nova.agent.security.SecretStore
import com.nova.agent.service.NovaAccessibilityService
import com.nova.agent.service.NovaNotifications
import com.nova.agent.settings.SettingsRepository
import com.nova.agent.tools.AskUserTool
import com.nova.agent.tools.CallContactTool
import com.nova.agent.tools.ContactResolver
import com.nova.agent.tools.ForgetTool
import com.nova.agent.tools.NextAlarmTool
import com.nova.agent.routines.RoutineChecker
import com.nova.agent.routines.RoutineRunner
import com.nova.agent.routines.RoutineStore
import com.nova.agent.routines.RunRoutineTool
import com.nova.agent.tools.RecallTool
import com.nova.agent.tools.RememberTool
import com.nova.agent.tools.MediaControlTool
import com.nova.agent.tools.OpenAppTool
import com.nova.agent.tools.PlayMusicTool
import com.nova.agent.tools.ReadNotificationsTool
import com.nova.agent.tools.RememberCorrectionTool
import com.nova.agent.tools.SendSmsTool
import com.nova.agent.tools.SendWhatsAppTool
import com.nova.agent.tools.SetAlarmTool
import com.nova.agent.tools.SetTimerTool
import com.nova.agent.tools.StartNavigationTool
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.tools.UseAppTool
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
 * Later milestones plug in here: Eagle verifier (M2), Whisper STT and its model store (M3),
 * phone-action tools and learned corrections (M4), the any-app loop (M5), memory and routines (M6).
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
    val corrections = CorrectionStore(app.filesDir, scope, log)
    val memory = MemoryStore(app.filesDir, scope, log)
    val routines = RoutineStore(app.filesDir, scope, log)
    val places = PlacesSource(settings, memory)
    val phoneNotifications = NotificationsSource(app, installedApps)

    val policy = ActionPolicy()
    val launchAcks = LaunchAcks()
    val launcher = ActivityLauncher(app, lockState, notifications, log, launchAcks)
    private val telephony = Telephony(app, log)
    private val contactResolver = ContactResolver(contacts, corrections, memory)
    val claude = ClaudeClients(secrets)
    private val openApp = OpenAppTool(installedApps, launcher)
    private val askUser = AskUserTool()
    private val screenAgent = ScreenAgent(
        clients = claude,
        policy = policy,
        lockState = lockState,
        apps = installedApps,
        log = log,
        conversation = conversation,
        sharedTools = listOf(openApp, askUser),
        prompts = { pipeline.prompts },
        serviceEnabled = { NovaAccessibilityService.isEnabled(app) },
    )

    /** Fixed order: the tools block is part of the cached prompt prefix. */
    val tools = ToolRegistry(
        listOf(
            StartNavigationTool(app, launcher, places, corrections),
            openApp,
            askUser,
            CallContactTool(contactResolver, telephony, launcher),
            SendSmsTool(contactResolver, telephony),
            SendWhatsAppTool(contactResolver, telephony, installedApps, launcher),
            PlayMusicTool(installedApps, launcher),
            MediaControlTool(app),
            SetAlarmTool(launcher),
            SetTimerTool(launcher),
            ReadNotificationsTool(phoneNotifications),
            RememberCorrectionTool(corrections, contacts, places),
            UseAppTool(installedApps, screenAgent),
            RememberTool(memory, contacts),
            ForgetTool(memory),
            RecallTool(memory),
            NextAlarmTool(app),
            RunRoutineTool(routines::routines, RoutineRunner(log)),
        )
    )
    val routineChecker = RoutineChecker(routines, installedApps, contacts) { tools }
    val executor = ActionExecutor(tools, policy, { lockState.isDeviceLocked }, log, conversation)
    val agent = ClaudeAgent(claude, tools, executor, log)

    val voiceprints = VoiceProfileStore(app)
    private val eagle = EagleEngine(app, secrets, log)
    val verifier = EagleSpeakerVerifier(eagle, voiceprints, settings, log)

    val whisperModels = WhisperModelStore(app, scope, log)
    val whisperStt = WhisperSpeechToText(whisperModels, log)

    val pipeline: NovaPipeline = NovaPipeline(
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
        corrections = corrections,
        memory = memory,
        routines = routines,
        executor = executor,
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
