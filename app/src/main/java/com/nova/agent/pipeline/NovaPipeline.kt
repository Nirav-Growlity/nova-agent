package com.nova.agent.pipeline

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.nova.agent.agent.AgentReply
import com.nova.agent.agent.ClaudeAgent
import com.nova.agent.agent.TurnContext
import com.nova.agent.agent.UserInput
import com.nova.agent.agent.UserTurn
import com.nova.agent.apps.InstalledApps
import com.nova.agent.audio.AudioCapture
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.AudioMode
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.audio.AudioRouteState
import com.nova.agent.audio.Earcon
import com.nova.agent.audio.MicRouter
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.CorrectionStore
import com.nova.agent.context.MemoryContext
import com.nova.agent.context.MemoryStore
import com.nova.agent.context.Preference
import com.nova.agent.context.QuietHours
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.routines.RoutineStore
import com.nova.agent.context.PlacesSource
import com.nova.agent.core.ChatMessage
import com.nova.agent.core.ChatRole
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.InputChannel
import com.nova.agent.core.LockState
import com.nova.agent.core.NovaEvent
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.PolicyContext
import com.nova.agent.settings.RecognizerAudio
import com.nova.agent.settings.SettingsRepository
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.voice.speaker.MicKind
import com.nova.agent.voice.speaker.SpeakerCheck
import com.nova.agent.voice.speaker.SpeakerVerifier
import com.nova.agent.voice.speaker.SpeechSegment
import com.nova.agent.voice.speaker.UtteranceBuffer
import com.nova.agent.voice.stt.Hypothesis
import com.nova.agent.voice.stt.SharedAudioPipe
import com.nova.agent.voice.stt.SpeechToText
import com.nova.agent.voice.stt.SttRequest
import com.nova.agent.voice.stt.SttResult
import com.nova.agent.voice.tts.TtsSpeaker
import com.nova.agent.voice.wake.AudioRingBuffer
import com.nova.agent.voice.wake.HeldAudio
import com.nova.agent.voice.wake.HeyNovaWakeWord
import com.nova.agent.voice.wake.WakeWordEngine
import com.nova.agent.voice.whisper.AudioFeatures
import com.nova.agent.voice.whisper.ClipRecorder
import com.nova.agent.voice.whisper.Endpointer
import com.nova.agent.voice.whisper.WhisperDetector
import com.nova.agent.voice.whisper.WhisperVerdict
import com.nova.agent.web.SearchText
import com.nova.agent.voice.whisper.WhisperSession
import com.nova.agent.voice.whisper.WhisperSpeechToText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import com.nova.agent.routines.RunRoutineTool
import com.nova.agent.service.VoiceService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The single place that drives an interaction from trigger to reply, for every channel.
 *
 * Mic handoff (the delicate part): the wake word reads from Nova's AudioRecord. When the wake word
 * fires, that record is stopped and released *before* SpeechRecognizer starts, because two
 * capture clients on the same mic either fail or get silence. After the interaction the record
 * is re-opened. In SHARED recognizer mode the record keeps running and its frames are piped
 * into the recognizer instead, so there is no handoff at all.
 *
 * Phone mode never listens while TTS plays: every step below is sequential, and the wake word
 * capture is paused for the whole interaction.
 *
 * Voice check (M2): the wake phrase is scored before anything audible happens, so another voice
 * is dropped without a beep. In SHARED mode the command, follow-ups and spoken answers are scored
 * too, and every score feeds one [SpeakerTrust] that ActionPolicy reads.
 *
 * Whisper mode (M3): the wake phrase (and in SHARED mode the command) is checked for whispering.
 * A whispered request is recorded by Nova itself until the user stops (record-first), transcribed
 * by on-device Whisper, answered quietly, and limited to SAFE actions unless the voice is
 * confirmed. For a few minutes afterwards ([WhisperSession]) the wake word is more sensitive.
 */
class NovaPipeline(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val audioModes: AudioModeManager,
    private val micRouter: MicRouter,
    private val focus: AudioFocusController,
    private val verifier: SpeakerVerifier,
    private val stt: SpeechToText,
    private val whisperStt: WhisperSpeechToText,
    private val tts: TtsSpeaker,
    private val agent: ClaudeAgent,
    private val apps: InstalledApps,
    private val contacts: ContactsSource,
    private val places: PlacesSource,
    private val corrections: CorrectionStore,
    private val memory: MemoryStore,
    private val routines: RoutineStore,
    private val executor: ActionExecutor,
    private val lockState: LockState,
    private val conversation: ConversationStore,
    private val log: EventLog,
) {
    private val _state = MutableStateFlow(PipelineState.STOPPED)
    val state: StateFlow<PipelineState> = _state

    private val _partial = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partial

    private val _lastReply = MutableStateFlow("")
    val lastReply: StateFlow<String> = _lastReply

    private val _wakeStatus = MutableStateFlow("Wake word off")
    val wakeStatus: StateFlow<String> = _wakeStatus

    val prompts = PromptBroker()

    private val interaction = Mutex()
    private var currentJob: Job? = null
    private val capture = AudioCapture(context.getSystemService(AudioManager::class.java), log)
    private val preRoll = AudioRingBuffer(16_000 * 3)
    /** SHARED mode: the frames sent to the recognizer, kept for the voice and whisper checks. */
    @Volatile private var utterance: UtteranceBuffer? = null
    /** Record-first mode: collects the utterance until the user stops. */
    @Volatile private var recorder: ClipRecorder? = null
    /** Fallback for [currentMic] before AudioRecord reports its route. */
    private var captureMic = MicKind.PHONE
    private val earcon = Earcon()

    private var wakeWanted = false
    private var engine: WakeWordEngine? = null
    private var engineSensitivity = -1f
    @Volatile private var sharedPipe: SharedAudioPipe? = null

    private val whisperDetector = WhisperDetector()
    private val whisperSession = WhisperSession()
    private var whisperExpiry: Job? = null
    /** This interaction was whispered: quiet replies, record-first follow-ups, stricter policy. */
    @Volatile private var conversationWhispered = false
    /** Room level from the wake word's pre-roll, used once to seed the next recording's endpointer. */
    private var backgroundDb: Double? = null

    /** Audio after the wake word, while the voice is checked: the user may already be talking. */
    private val held = HeldAudio()

    private enum class FrameSink { WAKE, HOLD, SHARED_STT, RECORD, NONE }
    @Volatile private var frameSink = FrameSink.NONE

    init {
        // Re-arm the wake word when the mode, headset or wake settings change while idle.
        combine(audioModes.state, settings.settings) { route, s ->
            listOf(route.mode, route.headsetMic?.id, s.earphoneSensitivity, s.phoneSensitivity, s.earphoneWakeMic)
        }.distinctUntilChanged().drop(1).let { flow ->
            scope.launch {
                flow.collect {
                    if (_state.value == PipelineState.IDLE_LISTENING && interaction.tryLock()) {
                        try { stopCapture(); resumeIdle() } finally { interaction.unlock() }
                    }
                }
            }
        }
        scope.launch {
            settings.settings.map { it.whisperDetection }.distinctUntilChanged().drop(1).collect { on ->
                if (!on) endWhisperState()
            }
        }
    }

    // ---------------------------------------------------------------- wake word lifecycle

    /** Called by VoiceService once it is in the foreground with the microphone type. */
    suspend fun enableWakeWord() {
        wakeWanted = true
        scope.launch { verifier.warmUp() }
        if (!_state.value.isBusy) interaction.withLock { resumeIdle() }
    }

    suspend fun disableWakeWord() {
        wakeWanted = false
        currentJob?.cancel()
        interaction.withLock {
            stopCapture()
            engine?.release(); engine = null; engineSensitivity = -1f
            micRouter.releaseHeadsetLink()
            _state.value = PipelineState.STOPPED
            _wakeStatus.value = "Wake word off"
        }
    }

    /** Back to IDLE_LISTENING (or STOPPED). Caller holds [interaction]. */
    private suspend fun resumeIdle() {
        _partial.value = ""
        // Old speech would be scored with the next wake word.
        stopCapture()
        preRoll.clear()
        engine?.reset()
        if (!wakeWanted) {
            micRouter.releaseHeadsetLink()
            _state.value = PipelineState.STOPPED
            return
        }
        var route: AudioRouteState
        var wake: WakeWordEngine
        do {
            route = audioModes.state.value
            wake = ensureEngine(route.mode) ?: run {
                micRouter.releaseHeadsetLink()
                _state.value = PipelineState.STOPPED
                return
            }
            // Loading takes a moment; settings or a headset may have changed meanwhile.
        } while (audioModes.state.value != route || sensitivity(route.mode) != engineSensitivity)
        // Earphone mode keeps the Bluetooth voice link up only if the user chose the headset mic
        // for the wake word; otherwise music stays in A2DP quality and the earbuds' touch controls
        // stay media controls until a command starts.
        fun wantsHeadset() = route.mode == AudioMode.EARPHONE && settings.current.earphoneWakeMic.usesHeadset(route.isBluetoothMic)
        var headsetMic = if (wantsHeadset()) micRouter.useHeadsetMic(route) else null
        // Asked again: the setting may have changed while the link came up.
        if (!wantsHeadset()) {
            micRouter.releaseHeadsetLink()
            headsetMic = null
        }
        // Pinned, so Android can't pick the earbuds' mic (and their call link) by itself.
        val preferred = headsetMic ?: micRouter.builtInMic()
        try {
            // State first: a wake word that fires while the lock is still held re-arms the sink
            // only if it already sees IDLE_LISTENING (see onWakeWord).
            _state.value = PipelineState.IDLE_LISTENING
            frameSink = FrameSink.WAKE
            captureMic = if (headsetMic != null) MicKind.HEADSET else MicKind.PHONE
            capture.start(
                // The phone mic gets the same effects its voiceprint was recorded with (VoiceMic).
                AudioCapture.Config(wake.sampleRate, wake.frameLength, preferred, useEffects = headsetMic == null),
                onDied = { scope.launch { reviveWakeCapture() } },
                listener = ::onFrame,
            )
            _wakeStatus.value = "Say \"${wake.keywordPhrase}\" (${route.mode.label} mode, sensitivity ${"%.2f".format(sensitivity(route.mode))})"
            log.add(NovaEvent.AudioRoute(capture.routedDeviceName, micRouter.describeOutput(route), "wake word, effects ${capture.effectsDescription}"))
        } catch (e: Exception) {
            frameSink = FrameSink.NONE
            micRouter.releaseHeadsetLink()
            _state.value = PipelineState.STOPPED
            _wakeStatus.value = "Mic unavailable: ${e.message}"
            log.error("Wake capture failed: ${e.message}")
        }
    }

    /** The mic died while waiting for "Hey Nova" (e.g. Android's audio service restarted): open it again. */
    private suspend fun reviveWakeCapture() {
        for (wait in MIC_RETRY_MS) {
            delay(wait)
            if (!wakeWanted || capture.isRunning || _state.value.isBusy) return
            // Busy with a request: that ends in resumeIdle, which opens the mic anyway.
            if (!interaction.tryLock()) return
            try { resumeIdle() } finally { interaction.unlock() }
            if (capture.isRunning) { log.info("Mic is back"); return }
        }
        log.error("Mic didn't come back; turn listening off and on")
    }

    private suspend fun ensureEngine(mode: AudioMode): WakeWordEngine? {
        val wanted = sensitivity(mode)
        engine?.let { if (engineSensitivity == wanted) return it }
        stopCapture()
        engine?.release(); engine = null
        return try {
            withContext(Dispatchers.Default) {
                HeyNovaWakeWord.create(context, wanted) { log.info("Wake word: ${it.describe()}") }
            }.also {
                engine = it; engineSensitivity = wanted
                log.info("Wake word ready: \"${it.keywordPhrase}\", sensitivity ${"%.2f".format(wanted)}")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _wakeStatus.value = "Wake word error: ${e.message}"
            log.error("Wake word failed to load: ${e.message}")
            null
        }
    }

    private fun sensitivity(mode: AudioMode): Float {
        val base = if (mode == AudioMode.EARPHONE) settings.current.earphoneSensitivity else settings.current.phoneSensitivity
        return whisperSession.sensitivity(base, System.currentTimeMillis())
    }

    /** Mic thread. */
    private fun onFrame(frame: ShortArray) {
        when (frameSink) {
            FrameSink.WAKE -> {
                preRoll.write(frame)
                if (engine?.process(frame) == true) {
                    held.clear()
                    frameSink = FrameSink.HOLD
                    scope.launch { onWakeWord() }
                }
            }
            // Locked against [listenFrom], so no frame overtakes the held ones or gets lost.
            FrameSink.HOLD -> synchronized(held) { if (frameSink == FrameSink.HOLD) held.add(frame) else deliver(frame) }
            else -> deliver(frame)
        }
    }

    private fun deliver(frame: ShortArray) {
        when (frameSink) {
            FrameSink.SHARED_STT -> {
                sharedPipe?.offer(frame)
                utterance?.append(frame)
            }
            FrameSink.RECORD -> recorder?.offer(frame)
            else -> Unit
        }
    }

    /** Sends the mic to [sink], starting with what the user said since the wake word. */
    private fun listenFrom(sink: FrameSink) = synchronized(held) {
        frameSink = sink
        held.drain().forEach(::deliver)
    }

    /** Which mic the running capture really uses. */
    private fun currentMic(): MicKind = capture.routedDeviceType?.let(MicKind::ofDeviceType) ?: captureMic

    private fun stopCapture() {
        frameSink = FrameSink.NONE
        capture.stop()
        held.clear()
    }

    // ---------------------------------------------------------------- triggers

    private suspend fun onWakeWord() {
        if (!interaction.tryLock()) {
            // Something else (typed command, push-to-talk) owns the pipeline. If it has already
            // finished and we're idle again, keep feeding the wake engine instead of going deaf.
            if (_state.value == PipelineState.IDLE_LISTENING) frameSink = FrameSink.WAKE
            return
        }
        // Grab the audio and its mic now, before the capture is stopped or reused.
        val wakeAudio = preRoll.snapshot()
        val wakeMic = currentMic()
        log.info("Wake word detected (score ${"%.2f".format(engine?.lastScore ?: 0f)})")
        // The phrase is the last second or so of the pre-roll; the rest gives the background level.
        val verdict = classify(wakeAudio.copyOfRange(maxOf(0, wakeAudio.size - WAKE_CLASSIFY_SAMPLES), wakeAudio.size), "wake word")
        val wakeWhispered = verdict?.isWhisper == true
        val recordFirst = listenRoute(InputChannel.VOICE_WAKE_WORD, wakeWhispered) == ListenRoute.RECORD_FIRST
        // The endpointer starts from the room level just measured, so speech in its first frame counts.
        backgroundDb = verdict?.floorDb
        if (recordFirst) scope.launch { whisperStt.warmUp() } // load while the user is still talking
        runExclusive(locked = true, keepMic = recordFirst) {
            _state.value = PipelineState.VERIFYING
            val raw = verifier.verify(wakeAudio, 16_000, wakeMic, SpeechSegment.WAKE_WORD)
            val whispered = wakeWhispered || raw.whisperProfile
            // A rejected whispered wake phrase starts unscored (SAFE only) rather than at a score of
            // 0, so a longer whispered command that does match can still establish trust.
            val check = if (whispered && !raw.accepted) SpeakerCheck.unverified("wake word; whisper not matched") else raw
            if (!check.accepted) {
                log.info("Wake word from another voice: dropped silently")
                return@runExclusive
            }
            voiceRequest(InputChannel.VOICE_WAKE_WORD, check, whispered, wakeAudio)
        }
    }

    /** Widget mic, QS tile long-press, (M3) media-button long-press: listen without a wake word. */
    fun pushToTalk() {
        if (_state.value.isBusy) { tts.stop(); return }
        // A button press proves the phone is in hand only if it's unlocked.
        val base = when {
            !lockState.isDeviceLocked -> SpeakerCheck.owner("push-to-talk, phone unlocked")
            verifier.isActive -> SpeakerCheck.unverified("push-to-talk while locked")
            else -> SpeakerCheck.assumedOwner("push-to-talk")
        }
        scope.launch {
            runExclusive(locked = false) { voiceRequest(InputChannel.VOICE_PUSH_TO_TALK, base, whispered = false) }
        }
    }

    /**
     * The assistant gesture (long-press home or power, corner swipe), while Nova is the default
     * assistant. Trusted like the earbud button, never like push-to-talk: anyone holding the
     * phone can make it, so the command's voice is checked and it is unverified until then. It isn't a
     * silent trigger, so it listens with the recognizer and normal earcons (WhisperRouting).
     */
    fun assistantGesture() {
        if (_state.value.isBusy) { tts.stop(); return }
        val base = if (verifier.isActive) SpeakerCheck.unverified("assistant gesture") else SpeakerCheck.assumedOwner("assistant gesture")
        scope.launch {
            runExclusive(locked = false) { voiceRequest(InputChannel.VOICE_ASSISTANT, base, whispered = false) }
        }
    }

    /**
     * Earbud / headset button long-press (VoiceTriggerActivity). Any app can send that intent, and
     * an unlocked phone doesn't prove a finger is on the earbud, so this is trusted like the wake
     * word, never like push-to-talk: the recorded command's voice is checked, and until it is the
     * request is unverified (or assumed, when voice check isn't set up).
     *
     * Returns the request, or null if Nova was busy (then the press only silences it).
     */
    fun mediaButton(): Job? {
        if (_state.value.isBusy) { tts.stop(); return null }
        val base = if (verifier.isActive) SpeakerCheck.unverified("media button") else SpeakerCheck.assumedOwner("media button")
        return scope.launch {
            runExclusive(locked = false) { voiceRequest(InputChannel.VOICE_MEDIA_BUTTON, base, whispered = false) }
        }
    }

    /** Every text channel lands here. Text that answers an open prompt is routed to it. */
    fun submitText(text: String, channel: InputChannel, shared: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty() && shared == null) return
        if (_state.value == PipelineState.ENROLLING) {
            conversation.add(ChatMessage(ChatRole.NOVA, "I'm recording your voiceprint. Send that again when it's done.", channel))
            return
        }
        if (shared == null && prompts.answerText(clean)) {
            conversation.add(ChatMessage(ChatRole.USER, clean, channel))
            return
        }
        scope.launch {
            runExclusive(locked = false) {
                runConversation(UserInput.Typed(clean.ifEmpty { "Here is something I shared." }, shared), channel, SpeakerTrust(SpeakerCheck.owner("typed")))
            }
        }
    }

    /**
     * Settings → Routines → Run now. Runs as a typed request on the chat channel through the same
     * run_routine tool and ActionExecutor (so the typed-while-locked rule, the own-words check and
     * every step's own policy check apply), without a Claude turn: the result is shown as is.
     * The routine is named by [id], so a rename or a namesake can't run a different one.
     */
    fun runRoutineNow(id: String, name: String) {
        if (_state.value == PipelineState.ENROLLING) return
        scope.launch { runExclusive(locked = false) { routineRun(id, name) } }
    }

    /**
     * The tap on a trigger's "… is ready. Tap to run.": the same run as [runRoutineNow]. If Nova is
     * busy with something else for longer than a moment, the routine doesn't queue behind it (it
     * would start at a surprising time); [onBusy] posts the notification again instead.
     */
    fun runRoutineFromTrigger(id: String, onBusy: () -> Unit) {
        scope.launch {
            val routine = routines.routines().firstOrNull { it.id == id }
            if (routine == null) {
                conversation.add(ChatMessage(ChatRole.NOVA, RunRoutineTool.GONE, InputChannel.CHAT))
                return@launch
            }
            if (_state.value == PipelineState.ENROLLING || !lockWithin(LOCK_WAIT_MS)) {
                log.info("TRIGGER tap: Nova is busy, posted again")
                onBusy()
                return@launch
            }
            // The tap also opens Chat; wait for it to be on screen, or a step that opens an app
            // would count as a background start and turn into a "tap to open" notification.
            withTimeoutOrNull(VISIBLE_WAIT_MS) {
                while (!com.nova.agent.ui.MainActivity.isResumed) delay(50)
            }
            runExclusive(locked = true, keepMic = false, heldForWake = false) { routineRun(routine.id, routine.name) }
        }
    }

    private suspend fun routineRun(id: String, name: String) {
        val channel = InputChannel.CHAT
        val typed = "Run my routine \"$name\""
        _state.value = PipelineState.ACTING
        conversation.add(ChatMessage(ChatRole.USER, typed, channel))
        val session = agent.session
        session.beginTurn()
        session.addUserWords(listOf(typed))
        val outcome = executor.run("run_routine", mapOf("id" to id), Host(channel, SpeakerTrust(SpeakerCheck.owner("typed"))), session)
        // An answer (deleted, "not sure which") comes back NOT_RUN: say so, never "Done.".
        deliver(outcome.userSummary ?: if (outcome.status == OutcomeStatus.DONE && !outcome.isError) "Done." else "That routine didn't run.", channel)
    }

    /**
     * A trigger's simple steps, run on the trigger alone (the per-routine opt-in). Only when Nova is
     * idle right now: never queued, never in the middle of the user's own request. Returns null when
     * busy (the caller posts "… is ready" instead). Nothing is spoken.
     */
    suspend fun <T> runUnattended(block: suspend () -> T): T? {
        if (_state.value.isBusy || !interaction.tryLock()) return null
        var result: T? = null
        runExclusive(locked = true, keepMic = false, heldForWake = false) {
            _state.value = PipelineState.ACTING
            result = block()
        }
        return result
    }

    private suspend fun lockWithin(ms: Long): Boolean {
        // A flag, not the timeout's return value: lock() can succeed just as the timeout fires.
        var locked = false
        withTimeoutOrNull(ms) { interaction.lock(); locked = true }
        return locked
    }

    /**
     * Voice enrollment and the voice test: pause the wake word and give [block] the mic.
     * Returns null if a request is running (we don't queue behind it, or it would run late).
     */
    suspend fun <T> withMicPaused(block: suspend () -> T): T? {
        // A flag, not the timeout's return value: lock() can succeed just as the timeout fires.
        var locked = false
        withTimeoutOrNull(LOCK_WAIT_MS) { interaction.lock(); locked = true }
        if (!locked) return null
        try {
            stopCapture()
            _state.value = PipelineState.ENROLLING
            return block()
        } finally {
            // The caller is usually cancelled here (Cancel button, leaving the screen), and
            // resumeIdle suspends; without NonCancellable we'd stay in ENROLLING holding the lock.
            withContext(NonCancellable) {
                micRouter.releaseHeadsetLink()
                try { resumeIdle() } finally { interaction.unlock() }
            }
        }
    }

    fun cancelCurrent() {
        tts.stop()
        currentJob?.cancel()
    }

    /** [keepMic]: the next listen records first, so the wake word's capture stays open for it. */
    /** [heldForWake]: the caller took the lock for a wake word (its capture may stay open). */
    private suspend fun runExclusive(locked: Boolean, keepMic: Boolean = false, heldForWake: Boolean = locked, block: suspend () -> Unit) {
        if (!locked) interaction.lock()
        tts.stop() // a voice sample from the Voice tab would be heard as the command
        conversationWhispered = false
        try {
            // SHARED recognizer audio or record-first after a wake word: keep the mic open so the
            // first word isn't lost to a mic restart. Everything else releases the mic now.
            val keepMicOpen = heldForWake && capture.isRunning && (keepMic || settings.current.recognizerAudio == RecognizerAudio.SHARED)
            if (!keepMicOpen) stopCapture() // else the sink stays on HOLD
            coroutineScope {
                val job = launch { block() }
                currentJob = job
                job.join()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.error("Interaction failed: ${e.message}")
        } finally {
            currentJob = null
            stopCapture()
            sharedPipe?.close(); sharedPipe = null
            focus.release()
            backgroundDb = null
            inAppTask = false
            VoiceService.releaseHold()
            // A media-button request that wasn't whispered loaded Whisper without starting whisper
            // state, so nothing else would free it.
            if (!whisperSession.isActive(System.currentTimeMillis())) scope.launch { whisperStt.release() }
            try { resumeIdle() } finally { interaction.unlock() }
        }
    }

    // ---------------------------------------------------------------- voice

    /** [whispered]: the trigger itself (the wake phrase) was whispered. [wakeAudio]: that phrase and what came before it. */
    private suspend fun voiceRequest(channel: InputChannel, base: SpeakerCheck, whispered: Boolean, wakeAudio: ShortArray? = null) {
        val trust = SpeakerTrust(base)
        scope.launch { verifier.warmUp() } // load while the user is still talking
        if (whispered) enterWhisper(trust)
        // The Bluetooth link takes about a second to come up. Beep after that, or the words right
        // after the beep are lost. A capture that is still running holds them, so it needn't wait.
        if (!capture.isRunning) {
            _state.value = PipelineState.TRANSCRIBING // busy: a second tap meanwhile must not queue a request
            commandMic(audioModes.state.value)
        }
        val quiet = quietEarcons(channel)
        if (wakeAudio != null && held.stillTalking(wakeAudio)) {
            log.info("Still talking after the wake word: no beep")
        } else {
            earcon.listening(micRouter.isHeadsetLinked, quiet)
            held.clear() // only a pause and Nova's own beep
        }
        val heard = listen(channel, NO_SPEECH_MS, PipelineState.TRANSCRIBING)
        if (heard == null) {
            earcon.giveUp(micRouter.isHeadsetLinked, quiet)
            return
        }
        if (!absorb(heard, trust)) {
            log.info("Command from another voice: dropped silently")
            return
        }
        runConversation(UserInput.Speech(heard.hypotheses), channel, trust)
    }

    /**
     * What one listen step heard: transcripts, its voice check (when Nova had the audio: SHARED or
     * record-first), and whether it was whispered.
     */
    private data class Heard(val hypotheses: List<Hypothesis>, val speaker: SpeakerCheck?, val whispered: Boolean = false)

    /**
     * Folds a listen result into the conversation. A whispered utterance whose voice doesn't match is
     * kept as unverified rather than dropped (see [SpeakerCheck.forWhisper]). Returns false if
     * it was someone else.
     */
    private fun absorb(heard: Heard, trust: SpeakerTrust): Boolean {
        val whispered = heard.whispered || heard.speaker?.whisperProfile == true
        val check = if (whispered) heard.speaker?.forWhisper() else heard.speaker
        if (!trust.refine(check)) return false
        trust.noteUtterance(check) // only after it's accepted: someone else's words check nothing
        if (whispered) enterWhisper(trust)
        return true
    }

    /** Marks this conversation as whispered and starts (or extends) whisper state. */
    private fun enterWhisper(trust: SpeakerTrust) {
        trust.markWhisper()
        if (!conversationWhispered) log.info("Whisper mode: quiet replies; simple actions only unless your voice is confirmed")
        conversationWhispered = true
        if (!settings.current.whisperDetection) return
        whisperSession.start(System.currentTimeMillis())
        whisperExpiry?.cancel()
        whisperExpiry = scope.launch {
            delay(whisperSession.remainingMs(System.currentTimeMillis()) + 100)
            whisperExpiry = null // so endWhisperState doesn't cancel the job it's running in
            endWhisperState()
        }
    }

    /**
     * Whisper state over (timeout or detection switched off): normal sensitivity, free the model.
     * NonCancellable: stopping halfway (wake word released, not re-created) would leave Nova deaf.
     */
    private suspend fun endWhisperState() = withContext(NonCancellable) {
        whisperSession.end()
        whisperExpiry?.cancel()
        whisperExpiry = null
        whisperStt.release()
        if (_state.value == PipelineState.IDLE_LISTENING && interaction.tryLock()) {
            try { stopCapture(); resumeIdle() } finally { interaction.unlock() }
        }
    }

    private fun listenRoute(channel: InputChannel, conversationWhispered: Boolean) = WhisperRouting.route(
        channel = channel,
        conversationWhispered = conversationWhispered,
        whisperState = whisperSession.isActive(System.currentTimeMillis()),
        whisperReady = whisperStt.isAvailable,
        detectionOn = settings.current.whisperDetection,
    )

    private fun quietEarcons(channel: InputChannel) =
        // In the earbuds only the user hears the beep, and it is the only sign that Nova is listening.
        (channel == InputChannel.VOICE_MEDIA_BUTTON && !micRouter.isHeadsetLinked) || conversationWhispered || whisperSession.isActive(System.currentTimeMillis())

    /** Runs the whisper detector off the main thread and logs what it measured. */
    private suspend fun isWhisper(audio: ShortArray, source: String): Boolean = classify(audio, source)?.isWhisper == true

    private suspend fun classify(audio: ShortArray, source: String): WhisperVerdict? {
        if (!settings.current.whisperDetection || audio.isEmpty()) return null
        val verdict = withContext(Dispatchers.Default) { whisperDetector.classify(audio) }
        log.add(NovaEvent.Whisper(source, verdict.isWhisper, verdict.describe()))
        return verdict
    }

    /** The headset's mic for a command in Earphone mode (brings its voice link up), else null. */
    private suspend fun commandMic(route: AudioRouteState): AudioDeviceInfo? =
        if (route.mode == AudioMode.EARPHONE) micRouter.useHeadsetMic(route) else {
            micRouter.releaseHeadsetLink(); null
        }

    /** One listen step: record-first + Whisper in whisper mode, otherwise SpeechRecognizer. */
    private suspend fun listen(channel: InputChannel, timeoutMs: Long, asState: PipelineState): Heard? =
        when (listenRoute(channel, conversationWhispered)) {
            ListenRoute.RECORD_FIRST -> listenRecorded(channel, timeoutMs, asState)
            ListenRoute.RECOGNIZER -> listenRecognizer(channel, timeoutMs, asState)
        }

    /**
     * Record-first: Nova's own capture runs until the [Endpointer] hears the user stop, then the
     * clip is checked for whispering, voice-checked (raw audio) and transcribed by Whisper
     * (gain-adjusted copy). No partial transcripts in this mode.
     */
    private suspend fun listenRecorded(channel: InputChannel, timeoutMs: Long, asState: PipelineState): Heard? {
        _state.value = asState
        _partial.value = ""
        val route = audioModes.state.value
        val preferred = commandMic(route)
        // Publish the recorder before the sink, so the mic thread never sees RECORD without it.
        val rec = ClipRecorder(Endpointer(noSpeechTimeoutMs = timeoutMs, initialFloorDb = backgroundDb))
        backgroundDb = null
        recorder = rec
        listenFrom(FrameSink.RECORD)
        try {
            if (!capture.isRunning) {
                captureMic = if (preferred != null) MicKind.HEADSET else MicKind.PHONE
                capture.start(AudioCapture.Config(16_000, AudioFeatures.FRAME, preferred, useEffects = preferred == null), listener = ::onFrame)
            }
        } catch (e: Exception) {
            frameSink = FrameSink.NONE
            recorder = null
            log.error("Mic unavailable for recording: ${e.message}")
            listenFailed = true
            return null
        }
        log.add(NovaEvent.AudioRoute(capture.routedDeviceName, micRouter.describeOutput(route), "${channel.label}, ${route.mode.label} mode, record-first (Whisper)"))
        focus.duck()
        val start = System.nanoTime()
        val mic: MicKind
        val clip = try {
            withTimeoutOrNull(timeoutMs + MAX_RECORD_MS) {
                while (!rec.done.isCompleted) {
                    delay(RECORD_POLL_MS)
                    if (rec.stalledMs() > MIC_STALL_MS) { log.error("Mic stopped delivering audio"); break }
                }
            }
            rec.finishNow() // no-op unless the loop above gave up early
            rec.done.await()
        } finally {
            focus.release()
            mic = currentMic()
            stopCapture()
            recorder = null
        }
        log.add(NovaEvent.Stage("record", (System.nanoTime() - start) / 1_000_000))
        if (clip == null || clip.speechFrames < MIN_SPEECH_FRAMES) return null

        val whispered = isWhisper(clip.audio, channel.label)
        val sttStart = System.nanoTime()
        val result = whisperStt.listen(SttRequest(clip = clip.audio))
        log.add(NovaEvent.Stage("stt", (System.nanoTime() - sttStart) / 1_000_000))
        return when (result) {
            is SttResult.Heard -> {
                log.add(NovaEvent.Transcript(result.hypotheses.map { it.text }, result.hypotheses.map { it.confidence ?: -1f }, result.engine))
                Heard(result.hypotheses, verifier.verify(clip.audio, 16_000, mic, SpeechSegment.UTTERANCE), whispered)
            }
            SttResult.NoSpeech -> null
            is SttResult.Failed -> { log.error("Whisper: ${result.message}"); listenFailed = true; null }
        }
    }

    /** One SpeechRecognizer session. Returns N-best hypotheses, or null on silence/failure. */
    private suspend fun listenRecognizer(channel: InputChannel, timeoutMs: Long, asState: PipelineState): Heard? {
        _state.value = asState
        _partial.value = ""
        val route = audioModes.state.value
        val preferred = commandMic(route)
        val shared = settings.current.recognizerAudio == RecognizerAudio.SHARED
        var pipe: SharedAudioPipe? = null
        var audio: UtteranceBuffer? = null
        var audioMic = captureMic
        if (shared) {
            pipe = SharedAudioPipe().also { sharedPipe = it }
            audio = UtteranceBuffer(MAX_UTTERANCE_SAMPLES).also { utterance = it }
            listenFrom(FrameSink.SHARED_STT)
            if (!capture.isRunning) {
                captureMic = if (preferred != null) MicKind.HEADSET else MicKind.PHONE
                try {
                    capture.start(AudioCapture.Config(16_000, 512, preferred, useEffects = preferred == null), listener = ::onFrame)
                } catch (e: Exception) { // e.g. a call has the mic; a question on screen can still be answered there
                    stopCapture()
                    pipe.close(); sharedPipe = null
                    utterance = null
                    log.error("Mic unavailable: ${e.message}")
                    listenFailed = true
                    return null
                }
            }
        } else {
            stopCapture() // hand the mic to SpeechRecognizer
        }
        log.add(
            NovaEvent.AudioRoute(
                mic = if (shared) capture.routedDeviceName else "SpeechRecognizer (wanted: ${micRouter.describeInput(preferred)})",
                output = micRouter.describeOutput(route),
                note = "${channel.label}, ${route.mode.label} mode, ${if (shared) "shared audio" else "direct mic"}",
            )
        )
        focus.duck()
        val start = System.nanoTime()
        val result = try {
            stt.listen(
                SttRequest(
                    biasing = biasingStrings(),
                    noSpeechTimeoutMs = timeoutMs,
                    audioSource = pipe?.readSide,
                ),
            ) { _partial.value = it }
        } finally {
            focus.release()
            if (shared) {
                audioMic = currentMic()
                stopCapture()
                pipe?.close(); sharedPipe = null
                utterance = null
            }
        }
        log.add(NovaEvent.Stage("stt", (System.nanoTime() - start) / 1_000_000))
        return when (result) {
            is SttResult.Heard -> {
                log.add(NovaEvent.Transcript(result.hypotheses.map { it.text }, result.hypotheses.map { it.confidence ?: -1f }, result.engine))
                val samples = audio?.toArray()
                val speaker = samples?.let { verifier.verify(it, 16_000, audioMic, SpeechSegment.UTTERANCE) }
                Heard(result.hypotheses, speaker, whispered = samples != null && isWhisper(samples, channel.label))
            }
            SttResult.NoSpeech -> null
            is SttResult.Failed -> { log.error("Speech recognition: ${result.message}"); listenFailed = true; null }
        }
    }

    // ---------------------------------------------------------------- agent turn(s)

    private suspend fun runConversation(firstInput: UserInput, firstChannel: InputChannel, trust: SpeakerTrust) {
        var input = firstInput
        var channel = firstChannel
        while (true) {
            val reply = agentTurn(input, channel, trust)
            deliver(reply.text, channel, reply.sources)
            // Safety net for replies that end in a question without using ask_user.
            if (!channel.isVoice || !reply.text.trimEnd().endsWith("?")) return
            val heard = listen(InputChannel.VOICE_FOLLOW_UP, FOLLOW_UP_MS, PipelineState.FOLLOW_UP) ?: return
            if (!absorb(heard, trust)) {
                log.info("Follow-up from another voice: conversation ended silently")
                return
            }
            input = UserInput.Speech(heard.hypotheses)
            channel = InputChannel.VOICE_FOLLOW_UP
        }
    }

    private suspend fun agentTurn(input: UserInput, channel: InputChannel, trust: SpeakerTrust): AgentReply {
        _state.value = PipelineState.THINKING
        val mode = audioModes.mode
        log.add(NovaEvent.Channel(channel, mode.label, lockState.isDeviceLocked))
        if (channel.isText) {
            log.add(NovaEvent.AudioRoute("none (typed)", if (shouldSpeak(channel)) micRouter.describeOutput(audioModes.state.value) else "text only", channel.label))
        }
        conversation.add(ChatMessage(ChatRole.USER, input.display(), channel))
        // So the first request after start sees memory and routines, and its tools do too.
        memory.awaitLoaded()
        routines.awaitLoaded()
        corrections.awaitLoaded()
        val ctx = TurnContext(
            channel = channel,
            audioMode = mode,
            phoneLocked = lockState.isDeviceLocked,
            whisper = channel.isVoice && whispered(trust),
            speakerConfidence = trust.current.confidence,
            repliesSpoken = shouldSpeak(channel),
            localTime = LOCAL_TIME.format(ZonedDateTime.now()),
            places = places.typed(),
            contacts = contacts.names(CONTACTS_IN_CONTEXT),
            learned = corrections.all.value,
            apps = apps.list().map { it.label },
            memory = MemoryContext.select(memory.facts(), input.words()),
            quietHoursNow = quietHoursNow(),
            routines = routines.routines().map { it.name },
        )
        if (shouldSpeak(channel)) tts.warmUp() // loads while Claude thinks
        val start = System.nanoTime()
        val untrusted = input is UserInput.Typed && input.shared != null
        val reply = agent.run(UserTurn.render(input, ctx), input.words(), untrusted, Host(channel, trust))
        log.add(NovaEvent.Stage("agent total", (System.nanoTime() - start) / 1_000_000))
        return reply
    }

    private suspend fun deliver(text: String, channel: InputChannel, sources: List<String> = emptyList()) {
        conversation.add(ChatMessage(ChatRole.NOVA, SearchText.withSources(text, sources), channel))
        _lastReply.value = text
        if (shouldSpeak(channel)) speak(text)
    }

    /** This conversation counts as whispered: detected, or the whisper voiceprint matched best. */
    private fun whispered(trust: SpeakerTrust) = conversationWhispered || trust.current.whisperProfile

    private suspend fun speak(text: String) {
        val mode = audioModes.mode
        val volume = WhisperRouting.replyVolume(mode, conversationWhispered, settings.current.phoneTtsVolume, quietHoursNow())
        if (volume == null) {
            log.info("Whispered request in Phone mode: reply shown as text only")
            return
        }
        _state.value = PipelineState.SPEAKING
        val start = System.nanoTime()
        tts.speak(text, volume, voiceLink = micRouter.isHeadsetLinked)
        log.add(NovaEvent.Stage("tts", (System.nanoTime() - start) / 1_000_000))
    }

    /** The user's remembered quiet hours (M6) cover the current local time. */
    fun quietHoursNow(): Boolean {
        val q = memory.preference(Preference.QUIET_HOURS)?.let(QuietHours::parse) ?: return false
        val now = java.time.LocalTime.now()
        return q.isQuiet(now.hour * 60 + now.minute)
    }

    /** Voice always gets a spoken reply; typed commands only in the modes the user enabled, never in quiet hours. */
    private fun shouldSpeak(channel: InputChannel): Boolean = when {
        channel.isVoice -> true
        quietHoursNow() -> false
        audioModes.mode == AudioMode.EARPHONE -> settings.current.speakTextRepliesInEarphone
        else -> settings.current.speakTextRepliesInPhone
    }

    private suspend fun biasingStrings(): List<String> =
        (contacts.names(100) + apps.list().map { it.label } + places.places().map { it.name } + listOf("Nova", "cancel", "yes", "no"))
            .distinct()

    // ---------------------------------------------------------------- talking back mid-task

    /** Nova is working inside another app: any question can be answered by voice, whatever the channel. */
    private var inAppTask = false
    /** The last listen step ended because the mic or the recognizer didn't work, not because nobody spoke. */
    private var listenFailed = false

    /**
     * Waits for the answer to [prompt] by voice, a tap or typing; the first usable one wins, also
     * while Nova is still speaking. Silence and words that aren't an answer are not a "no": Nova
     * listens again, then (when there is a screen to answer on) keeps the buttons up for a while.
     * [understand] turns what was heard into an answer, or null if it isn't one.
     */
    private suspend fun answerTo(prompt: PendingPrompt, channel: InputChannel, understand: (Heard) -> PromptAnswer?): PromptAnswer? {
        val byVoice = channel.isVoice || (inAppTask && mayListen())
        val tapMs = if (inAppTask) TASK_ANSWER_MS else if (channel.isVoice) 0L else TEXT_ANSWER_MS
        val deadline = System.currentTimeMillis() + tapMs
        return coroutineScope {
            val tapped = async { prompt.answer.await() }
            val spoken = async { askAloud(prompt, channel, byVoice, understand) }
            try {
                select<PromptAnswer?> {
                    tapped.onAwait { it }
                    spoken.onAwait { it }
                } ?: run {
                    _state.value = PipelineState.FOLLOW_UP
                    withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1)) { tapped.await() }
                }
            } finally {
                spoken.cancel(); tapped.cancel()
            }
        }
    }

    /** Says the question and listens for the answer, more than once if needed. Null when none came. */
    private suspend fun askAloud(prompt: PendingPrompt, channel: InputChannel, byVoice: Boolean, understand: (Heard) -> PromptAnswer?): PromptAnswer? {
        val aloud = shouldSpeak(channel)
        if (aloud) speak(prompt.text)
        if (!byVoice) return null
        val rounds = if (inAppTask) TASK_LISTENS else VOICE_LISTENS
        var failures = 0
        for (round in 1..rounds) {
            // Like a command: the Bluetooth link first, then the beep, or the first words are lost.
            if (!capture.isRunning) commandMic(audioModes.state.value)
            listenFailed = false
            val heard = try {
                focus.exclusive() // a video in the app must not answer for the user
                earcon.listening(micRouter.isHeadsetLinked, quietEarcons(channel))
                prompt.listening.value = true
                listen(InputChannel.VOICE_FOLLOW_UP, FOLLOW_UP_MS, PipelineState.FOLLOW_UP)
            } finally {
                prompt.listening.value = false
                focus.release()
            }
            if (heard == null) {
                if (listenFailed && ++failures >= MAX_LISTEN_FAILURES) return null // the buttons still work
                continue
            }
            understand(heard)?.let { return it }
            log.info("That wasn't an answer Nova could use; asking again")
            if (aloud && round < rounds && prompt is PendingPrompt.Confirm) speak("Sorry, was that a yes or a no?")
        }
        return null
    }

    /** Android lets Nova record now: the mic service is up, or Nova itself is on screen. */
    private fun mayListen(): Boolean =
        context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (VoiceService.running || com.nova.agent.ui.MainActivity.isResumed)

    private sealed class Reply {
        data class Voice(val heard: Heard?) : Reply()
        data class Typed(val answer: PromptAnswer) : Reply()
    }

    /** Listen by voice and accept a tap/typed answer at the same time; first one wins. */
    private suspend fun voiceOrTap(prompt: PendingPrompt, timeoutMs: Long): Reply = coroutineScope {
        val voice = async { listen(InputChannel.VOICE_FOLLOW_UP, timeoutMs, PipelineState.FOLLOW_UP) }
        val typed = async { prompt.answer.await() }
        val result = select {
            voice.onAwait { Reply.Voice(it) }
            typed.onAwait { Reply.Typed(it) }
        }
        voice.cancel(); typed.cancel()
        result
    }

    private inner class Host(private val channel: InputChannel, private val trust: SpeakerTrust) : InteractionHost {

        // Read at decision time, so a lower score from a follow-up or answer counts.
        override fun policyContext() = PolicyContext(
            channel = channel,
            audioMode = audioModes.mode,
            deviceLocked = lockState.isDeviceLocked,
            speakerConfidence = trust.current.confidence,
            whisper = channel.isVoice && whispered(trust),
            commandUnverified = channel.isVoice && (!verifier.isActive || !trust.commandChecked),
            quietHours = quietHoursNow(),
        )

        override suspend fun appTaskStarted() {
            inAppTask = true
            if (!VoiceService.holdForTask(context)) log.info("App task: no mic while another app is open, so questions need a tap")
        }

        override fun appTaskEnded() { inAppTask = false }

        override suspend fun askUser(question: String, options: List<String>): String? {
            conversation.add(ChatMessage(ChatRole.NOVA, question, channel))
            _lastReply.value = question
            val prompt = prompts.open(PendingPrompt.Question(question, options))
            try {
                val answer = answerTo(prompt, channel) { heard ->
                    if (!absorb(heard, trust)) {
                        log.info("Answer from another voice: ignored")
                        null
                    } else {
                        conversation.add(ChatMessage(ChatRole.USER, heard.hypotheses.first().text, InputChannel.VOICE_FOLLOW_UP))
                        PromptAnswer.Text(UserTurn.renderSpeechAnswer(heard.hypotheses))
                    }
                }
                return (answer as? PromptAnswer.Text)?.text
            } finally {
                prompts.close(prompt)
                _state.value = PipelineState.THINKING
            }
        }

        override suspend fun confirm(prompt: String): Boolean {
            conversation.add(ChatMessage(ChatRole.NOVA, prompt, channel))
            _lastReply.value = prompt
            val pending = prompts.open(PendingPrompt.Confirm(prompt))
            try {
                // No answer at all is a no.
                return answerTo(pending, channel) { heard ->
                    val words = heard.hypotheses.map { it.text }
                    val voiceOk = trust.acceptsSpokenYes(heard.speaker)
                    absorb(heard, trust)
                    when {
                        Replies.isNo(words) -> PromptAnswer.No // always safe, so it needs no voice match
                        !Replies.isYes(words, prompt) -> null
                        voiceOk -> PromptAnswer.Yes
                        else -> { log.info("Spoken \"yes\" didn't match your voice well enough: not counted"); null }
                    }
                } == PromptAnswer.Yes
            } finally {
                prompts.close(pending)
                _state.value = PipelineState.ACTING
            }
        }

        override suspend fun cancelWindow(announcement: String): Boolean {
            conversation.add(ChatMessage(ChatRole.NOVA, announcement, channel))
            _lastReply.value = announcement
            val pending = prompts.open(PendingPrompt.CancelWindow(announcement, System.currentTimeMillis() + CANCEL_WINDOW_MS))
            try {
                if (channel.isVoice) {
                    speak(announcement)
                    val r = withTimeoutOrNull(CANCEL_WINDOW_MS + RECOGNIZER_SLACK_MS) { voiceOrTap(pending, CANCEL_WINDOW_MS) }
                    val cancelled = when (r) {
                        // Cancelling is always safe, so it doesn't need a voice match.
                        is Reply.Voice -> r.heard?.hypotheses?.map { it.text }?.let(Replies::isCancel) ?: false
                        is Reply.Typed -> r.answer == PromptAnswer.Cancel
                        null -> false
                    }
                    if (cancelled) deliver("Cancelled.", channel)
                    return !cancelled
                }
                if (shouldSpeak(channel)) speak(announcement)
                _state.value = PipelineState.ACTING
                val cancelled = withTimeoutOrNull(CANCEL_WINDOW_MS) { pending.answer.await() } == PromptAnswer.Cancel
                if (cancelled) conversation.add(ChatMessage(ChatRole.NOVA, "Cancelled.", channel))
                return !cancelled
            } finally {
                prompts.close(pending)
                _state.value = PipelineState.ACTING
            }
        }

        override fun onActionEvent(text: String) {
            _state.value = PipelineState.ACTING
        }
    }

    companion object {
        const val NO_SPEECH_MS = 6_000L
        const val FOLLOW_UP_MS = 8_000L
        const val CANCEL_WINDOW_MS = 3_000L
        private const val RECOGNIZER_SLACK_MS = 4_000L
        private const val TEXT_ANSWER_MS = 120_000L
        /** A question over another app: how long its buttons stay up, listening included. */
        private const val TASK_ANSWER_MS = 90_000L
        /** How often Nova listens for one answer. */
        private const val TASK_LISTENS = 3
        private const val VOICE_LISTENS = 2
        private const val MAX_LISTEN_FAILURES = 2
        private const val CONTACTS_IN_CONTEXT = 200
        private val LOCAL_TIME = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH)
        private const val LOCK_WAIT_MS = 1_500L
        private const val VISIBLE_WAIT_MS = 3_000L
        /** 20 s at 16 kHz: longer than the recognizer's max utterance. */
        private const val MAX_UTTERANCE_SAMPLES = 16_000 * 20
        /** 2 s of pre-roll: the wake phrase plus a little background before it. */
        private val MIC_RETRY_MS = longArrayOf(1_000, 3_000, 10_000, 30_000)
        private const val WAKE_CLASSIFY_SAMPLES = 16_000 * 2
        /** Endpointer cap (12 s of speech) plus slack; the recorder normally ends well before. */
        private const val MAX_RECORD_MS = 14_000L
        /** Below ≈160 ms of speech there's nothing worth sending to Whisper (it would invent text). */
        private const val MIN_SPEECH_FRAMES = 5
        private const val RECORD_POLL_MS = 50L
        /** A live AudioRecord delivers a frame every 32 ms (zeros if silenced); 1.5 s of nothing = dead. */
        private const val MIC_STALL_MS = 1_500L
    }
}
