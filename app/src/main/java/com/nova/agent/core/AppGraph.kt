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
import com.nova.agent.service.AccessibilitySwitch
import com.nova.agent.service.AndroidAccessibilityPort
import com.nova.agent.service.NovaAccessibilityService
import com.nova.agent.service.NovaNotifications
import com.nova.agent.settings.SettingsRepository
import com.nova.agent.tools.AskUserTool
import com.nova.agent.tools.CallContactTool
import com.nova.agent.tools.ContactResolver
import com.nova.agent.tools.ForgetTool
import com.nova.agent.tools.NextAlarmTool
import com.nova.agent.policy.PolicyContext
import com.nova.agent.routines.Routine
import com.nova.agent.routines.CreateRoutineTool
import com.nova.agent.routines.RoutineChecker
import com.nova.agent.routines.triggers.AndroidAlarm
import com.nova.agent.routines.triggers.AndroidFences
import com.nova.agent.routines.triggers.FencePrefs
import com.nova.agent.reminders.Reminder
import com.nova.agent.reminders.ReminderPort
import com.nova.agent.reminders.ReminderScheduler
import com.nova.agent.reminders.ReminderStore
import com.nova.agent.routines.triggers.FenceScheduler
import com.nova.agent.routines.triggers.Locator
import com.nova.agent.routines.triggers.PlacePinStore
import com.nova.agent.routines.triggers.PlacePins
import com.nova.agent.routines.triggers.ReadyTokens
import com.nova.agent.routines.triggers.TriggerFire
import com.nova.agent.routines.triggers.TriggerPrefs
import com.nova.agent.routines.triggers.TriggerReceiver
import com.nova.agent.routines.triggers.TriggerScheduler
import com.nova.agent.routines.triggers.UnattendedRun
import com.nova.agent.routines.RoutineRunner
import com.nova.agent.routines.RoutineStore
import com.nova.agent.routines.RunRoutineTool
import com.nova.agent.tools.RecallTool
import com.nova.agent.tools.RememberTool
import com.nova.agent.tools.CancelReminderTool
import com.nova.agent.tools.ListRemindersTool
import com.nova.agent.tools.MediaControlTool
import com.nova.agent.tools.OpenAppTool
import com.nova.agent.tools.FindVideosTool
import com.nova.agent.tools.FoundVideos
import com.nova.agent.tools.PlayMusicTool
import com.nova.agent.tools.PlayVideoTool
import com.nova.agent.tools.ReadNotificationsTool
import com.nova.agent.tools.RememberCorrectionTool
import com.nova.agent.tools.SendSmsTool
import com.nova.agent.tools.SendWhatsAppTool
import com.nova.agent.tools.ReminderDesk
import com.nova.agent.tools.SetAlarmTool
import com.nova.agent.tools.SetReminderTool
import com.nova.agent.tools.SetTimerTool
import com.nova.agent.tools.SetVolumeTool
import com.nova.agent.tools.StartNavigationTool
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.tools.TorchTool
import com.nova.agent.tools.UseAppTool
import com.nova.agent.tools.WebSearchTool
import com.nova.agent.web.WebSearch
import com.nova.agent.web.YouTubeSearch
import com.nova.agent.voice.speaker.SpeakerModel
import com.nova.agent.voice.speaker.VoiceCheck
import com.nova.agent.voice.speaker.VoiceEnrollment
import com.nova.agent.voice.speaker.VoiceMic
import com.nova.agent.voice.speaker.VoiceProfileStore
import com.nova.agent.voice.speaker.VoiceprintVerifier
import com.nova.agent.voice.stt.AndroidSpeechToText
import com.nova.agent.voice.stt.ListenModelStore
import com.nova.agent.voice.stt.OnDeviceSpeechToText
import com.nova.agent.voice.stt.SpeechDetector
import com.nova.agent.voice.tts.AndroidVoice
import com.nova.agent.voice.tts.NovaVoice
import com.nova.agent.voice.tts.NovaVoiceModel
import com.nova.agent.voice.tts.NovaVoiceStore
import com.nova.agent.voice.tts.TtsSpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Hand-wired dependency graph (no DI framework). Everything lives for the life of the process;
 * the pipeline is app-scoped so text channels work even when the voice service is off.
 * Later milestones plug in here: the voice check (M2), on-device speech recognition and its model store (M3),
 * phone-action tools and learned corrections (M4), the any-app loop (M5), memory and routines (M6),
 * routine triggers (M7).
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
    val voiceModel = NovaVoiceStore(File(app.noBackupFilesDir, "models/${NovaVoiceModel.folder}"), scope, log)
    val novaVoice = NovaVoice(voiceModel, scope, log)
    val tts = TtsSpeaker(audioFocus, novaVoice, AndroidVoice(app, log), { voiceModel.isReady }, { settings.current.speakingVoice }, log)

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
    /** Nova's accessibility service, on only during a use_app task once the user allowed that. */
    val accessibility = AccessibilitySwitch(
        port = AndroidAccessibilityPort(app),
        component = NovaAccessibilityService.component(app).flattenToString(),
        instance = NovaAccessibilityService.instance,
        log = log,
    )
    private val screenAgent = ScreenAgent(
        clients = claude,
        policy = policy,
        lockState = lockState,
        apps = installedApps,
        log = log,
        conversation = conversation,
        sharedTools = listOf(openApp, askUser),
        prompts = { pipeline.prompts },
        accessibility = accessibility,
    )

    val reminderStore = ReminderStore(app.filesDir, scope, log)
    private val reminderAlarm = AndroidAlarm(app, log, TriggerReceiver.ACTION_REMINDER)
    val reminders = ReminderScheduler(
        port = object : ReminderPort {
            override suspend fun load(): List<Reminder>? {
                reminderStore.awaitLoaded()
                return if (reminderStore.isReadable) reminderStore.all.value else null
            }
            override suspend fun remove(ids: Set<String>) = reminderStore.remove(ids)
        },
        alarm = reminderAlarm,
        show = notifications::postReminder,
        clock = System::currentTimeMillis,
        zone = ZoneId::systemDefault,
        log = log,
    )

    /** Sets the reminder alarm again and shows what is due; returns when done. */
    suspend fun rearmReminders(reason: String) {
        try {
            reminders.rearm(reason)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("REMINDER re-arm failed (${e.javaClass.simpleName})")
        }
    }

    private val reminderDesk = object : ReminderDesk {
        override suspend fun all(): List<Reminder> {
            reminderStore.awaitLoaded()
            check(reminderStore.isReadable) { "the reminders can't be read right now; restart Nova and try again" }
            return reminderStore.all.value
        }
        override suspend fun add(reminder: Reminder) = reminderStore.add(reminder)
        override suspend fun remove(id: String) = reminderStore.remove(setOf(id))
        override suspend fun arm() = reminders.rearm("reminder change")
        override val visible get() = notifications.canShowReminders
        override val exact get() = reminderAlarm.canExact
        override fun now(): LocalDateTime = LocalDateTime.now()
    }

    private val foundVideos = FoundVideos()

    /** Fixed order: the tools block is part of the cached prompt prefix. */
    val tools: ToolRegistry = ToolRegistry(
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
            // Appended (the tools block is a cached prefix). Lazy: the checker plans steps with these tools.
            CreateRoutineTool(
                check = { r -> routineChecker.check(r, routineChecker.env()) },
                save = { r -> routineChecker.save(r) },
            ),
            SetReminderTool(reminderDesk),
            ListRemindersTool(reminderDesk),
            CancelReminderTool(reminderDesk),
            TorchTool(app),
            SetVolumeTool(app),
            WebSearchTool(WebSearch(log = log::info), enabled = { settings.current.liveAnswers }),
            FindVideosTool(YouTubeSearch(log = log::info), foundVideos),
            PlayVideoTool(installedApps, launcher, foundVideos),
        )
    )
    val pins = PlacePinStore(app.filesDir, scope, log)
    val locator = Locator(app)
    val routineChecker: RoutineChecker = RoutineChecker(
        routines, installedApps, contacts, { tools },
        places = { memory.awaitLoaded(); memory.places().map { it.name } },
        pinned = { pins.awaitLoaded(); PlacePins.prune(pins.pins(), memory.places()).map { it.placeKey }.toSet() },
    )
    val executor = ActionExecutor(tools, policy, { lockState.isDeviceLocked }, log, conversation)
    val agent = ClaudeAgent(claude, tools, executor, log)

    val voiceprints = VoiceProfileStore(app)
    private val speakerModel = SpeakerModel(app, log)
    val verifier = VoiceprintVerifier(speakerModel, voiceprints, settings, log)

    val listenModel = ListenModelStore(app, scope, log)
    val ownStt = OnDeviceSpeechToText(listenModel, scope, log)

    val pipeline: NovaPipeline = NovaPipeline(
        context = app,
        scope = scope,
        settings = settings,
        audioModes = audioModes,
        micRouter = micRouter,
        focus = audioFocus,
        verifier = verifier,
        stt = AndroidSpeechToText(app, log),
        ownStt = ownStt,
        detector = SpeechDetector(app, log),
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

    // ------------------------------------------------------------ triggers (M7)

    private val triggerPrefs = TriggerPrefs(app)
    val readyTokens = ReadyTokens(triggerPrefs)
    val triggerAlarm = AndroidAlarm(app, log)
    val triggers = TriggerScheduler(
        routines = { routines.awaitLoaded(); routines.routines() },
        alarm = triggerAlarm,
        state = triggerPrefs,
        fire = ::onTriggerFired,
        clock = System::currentTimeMillis,
        zone = ZoneId::systemDefault,
        log = log,
    )
    /** Arrival and leaving triggers: framework proximity alerts at pinned places. */
    val fences = FenceScheduler(
        routines = { routines.awaitLoaded(); routines.routines() },
        places = { memory.awaitLoaded(); memory.places() },
        pins = { pins.awaitLoaded(); pins.pins() },
        placesKnown = { memory.isReadable },
        port = AndroidFences(app, locator, log),
        state = FencePrefs(app),
        allowed = { locator.hasFine && locator.hasBackground },
        insideNow = locator::insideNow,
        fire = ::onTriggerFired,
        clock = System::currentTimeMillis,
        log = log,
    )

    /** Re-arms place triggers; [force] after a reboot or an app update, which clear them. */
    fun rearmPlaces(reason: String, force: Boolean = false) {
        scope.launch { rearmPlacesNow(reason, force) }
    }

    /** Re-arms place triggers and returns when done (a receiver waits for this before finishing). */
    suspend fun rearmPlacesNow(reason: String, force: Boolean = false) {
        try {
            fences.rearm(reason, force)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("TRIGGER place re-arm failed (${e.javaClass.simpleName})")
        }
    }

    private val unattended = UnattendedRun(executor, RoutineRunner(log)) {
        PolicyContext(
            channel = InputChannel.CHAT,
            audioMode = audioModes.mode,
            deviceLocked = lockState.isDeviceLocked || lockState.isKeyguardShowing,
            speakerConfidence = 0f,
            quietHours = pipeline.quietHoursNow(),
        )
    }

    /**
     * A trigger came up. A trigger is not the user: normally this only posts "… is ready. Tap to
     * run.". Only a routine opted in and made of simple steps runs on its own, and only when the
     * phone is unlocked, on, idle and outside quiet hours (TriggerFire.decide); its steps then go
     * through the executor with an unattended context.
     */
    private suspend fun onTriggerFired(routine: Routine) {
        memory.awaitLoaded() // quiet hours live in memory; a boot or alarm can start a cold process
        val quiet = pipeline.quietHoursNow()
        val phone = TriggerFire.Phone(
            locked = lockState.isDeviceLocked || lockState.isKeyguardShowing,
            screenOn = lockState.isScreenOn,
            quietHours = quiet,
            idle = !pipeline.state.value.isBusy,
        )
        when (val action = TriggerFire.decide(routine, phone)) {
            is TriggerFire.Action.Notify -> postRoutineReady(routine, action.silent)
            TriggerFire.Action.RunSimpleSteps -> {
                val result = pipeline.runUnattended { unattended.run(routine) }
                when {
                    result == null -> postRoutineReady(routine, quiet)
                    result.allDone -> notifications.postRoutineRan(routine.id, routine.name, result.summary, silent = quiet)
                    // Some steps ran: say what happened rather than offer the whole routine again.
                    else -> {
                        log.info("TRIGGER \"${routine.name}\": a step needs you")
                        notifications.postRoutineRan(routine.id, routine.name, result.summary, silent = quiet)
                    }
                }
            }
        }
    }

    private fun postRoutineReady(routine: Routine, silent: Boolean) =
        notifications.postRoutineReady(routine.id, routine.name, readyTokens.issue(routine.id), silent)

    /** Posts "… is ready" again (the tap found Nova busy). */
    fun postRoutineReady(routineId: String) {
        val routine = routines.routines().firstOrNull { it.id == routineId } ?: return
        postRoutineReady(routine, pipeline.quietHoursNow())
    }

    private val voiceMic = VoiceMic(app, micRouter, audioModes, log)
    val voiceCheck = VoiceCheck(
        store = voiceprints,
        enrollment = VoiceEnrollment(speakerModel, voiceprints, voiceMic, micRouter, audioFocus, log),
        voiceMic = voiceMic,
        verifier = verifier,
        pipeline = pipeline,
        audioModes = audioModes,
        focus = audioFocus,
    )

    init {
        // Nova was killed mid-task: don't leave accessibility on.
        scope.launch { accessibility.turnOffIfIdle() }
        scope.launch { runCatching { secrets.deleteRetired() } }
        // App start, then every routine change (save, edit, delete): re-arm. The first value is the
        // loaded list, which also re-arms after a force-stop cleared the alarm.
        scope.launch {
            routines.awaitLoaded()
            var reason = "app start"
            routines.all.collect {
                try {
                    triggers.rearm(reason)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    log.error("TRIGGER re-arm failed (${e.javaClass.simpleName})")
                }
                reason = "routine change"
            }
        }
        // The same for reminders: at app start (also shows what came due meanwhile) and on every change.
        scope.launch {
            reminderStore.awaitLoaded()
            var reason = "app start"
            reminderStore.all.collect {
                rearmReminders(reason)
                reason = "reminder change"
            }
        }
        // Place triggers follow routines, memory (a place forgotten or moved) and pins.
        scope.launch {
            routines.awaitLoaded(); memory.awaitLoaded(); pins.awaitLoaded()
            var reason = "app start"
            combine(routines.all, memory.all, pins.all) { _, _, _ -> }.collect {
                // Unreadable memory looks empty: pruning then would throw away every pin.
                if (memory.isReadable) runCatching { pins.prune(memory.places()) }
                rearmPlaces(reason)
                reason = "change"
            }
        }
    }
}
