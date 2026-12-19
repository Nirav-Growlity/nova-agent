package com.nova.agent.pipeline

import android.content.Context
import android.media.AudioManager
import com.nova.agent.agent.ClaudeAgent
import com.nova.agent.agent.TurnContext
import com.nova.agent.agent.UserInput
import com.nova.agent.agent.UserTurn
import com.nova.agent.apps.InstalledApps
import com.nova.agent.audio.AudioCapture
import com.nova.agent.audio.AudioFocusController
import com.nova.agent.audio.AudioMode
import com.nova.agent.audio.AudioModeManager
import com.nova.agent.audio.Earcon
import com.nova.agent.audio.MicRouter
import com.nova.agent.context.ContactsSource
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
import com.nova.agent.security.Secret
import com.nova.agent.security.SecretStore
import com.nova.agent.settings.EarphoneWakeMic
import com.nova.agent.settings.RecognizerAudio
import com.nova.agent.settings.SettingsRepository
import com.nova.agent.voice.speaker.SpeakerCheck
import com.nova.agent.voice.speaker.SpeakerVerifier
import com.nova.agent.voice.stt.Hypothesis
import com.nova.agent.voice.stt.SharedAudioPipe
import com.nova.agent.voice.stt.SpeechToText
import com.nova.agent.voice.stt.SttRequest
import com.nova.agent.voice.stt.SttResult
import com.nova.agent.voice.tts.TtsSpeaker
import com.nova.agent.voice.wake.AudioRingBuffer
import com.nova.agent.voice.wake.PorcupineWakeWord
import com.nova.agent.voice.wake.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The single place that drives an interaction from trigger to reply, for every channel.
 *
 * Mic handoff (the delicate part): Porcupine reads from Nova's AudioRecord. When the wake word
 * fires, that record is stopped and released *before* SpeechRecognizer starts, because two
 * capture clients on the same mic either fail or get silence. After the interaction the record
 * is re-opened. In SHARED recognizer mode the record keeps running and its frames are piped
 * into the recognizer instead, so there is no handoff at all.
 *
 * Phone mode never listens while TTS plays: every step below is sequential, and the wake word
 * capture is paused for the whole interaction.
 */
class NovaPipeline(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val audioModes: AudioModeManager,
    private val micRouter: MicRouter,
    private val focus: AudioFocusController,
    private val verifier: SpeakerVerifier,
    private val stt: SpeechToText,
    private val tts: TtsSpeaker,
    private val agent: ClaudeAgent,
    private val apps: InstalledApps,
    private val contacts: ContactsSource,
    private val places: PlacesSource,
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
    private val preRoll = AudioRingBuffer(16_000 * 2)
    private val earcon = Earcon()

    private var wakeWanted = false
    private var engine: WakeWordEngine? = null
    private var engineSensitivity = -1f
    private var sharedPipe: SharedAudioPipe? = null

    private enum class FrameSink { WAKE, SHARED_STT, NONE }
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
    }

    // ---------------------------------------------------------------- wake word lifecycle

    /** Called by VoiceService once it is in the foreground with the microphone type. */
    suspend fun enableWakeWord() {
        wakeWanted = true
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
        if (!wakeWanted) {
            micRouter.releaseHeadsetLink()
            _state.value = PipelineState.STOPPED
            return
        }
        val route = audioModes.state.value
        val wake = ensureEngine(route.mode) ?: run {
            micRouter.releaseHeadsetLink()
            _state.value = PipelineState.STOPPED
            return
        }
        // Earphone mode keeps the Bluetooth voice link up only if the user chose the headset mic
        // for the wake word; otherwise music stays in A2DP quality until a command starts.
        val preferred = if (route.mode == AudioMode.EARPHONE && settings.current.earphoneWakeMic == EarphoneWakeMic.HEADSET) {
            micRouter.useHeadsetMic(route)
        } else {
            micRouter.releaseHeadsetLink(); null
        }
        try {
            // State first: a wake word that fires while the lock is still held re-arms the sink
            // only if it already sees IDLE_LISTENING (see onWakeWord).
            _state.value = PipelineState.IDLE_LISTENING
            frameSink = FrameSink.WAKE
            capture.start(
                AudioCapture.Config(wake.sampleRate, wake.frameLength, preferred, useEffects = route.mode == AudioMode.PHONE),
                ::onFrame,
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

    private suspend fun ensureEngine(mode: AudioMode): WakeWordEngine? {
        val wanted = sensitivity(mode)
        engine?.let { if (engineSensitivity == wanted) return it }
        stopCapture()
        engine?.release(); engine = null
        val key = secrets.get(Secret.PICOVOICE_ACCESS_KEY)
        if (key == null) {
            _wakeStatus.value = "Add your Picovoice AccessKey in Settings to use the wake word"
            return null
        }
        return try {
            PorcupineWakeWord.create(context, key, wanted).also {
                engine = it; engineSensitivity = wanted
                log.info("Porcupine ready: ${PorcupineWakeWord.describeKeyword(context)}, sensitivity $wanted")
            }
        } catch (e: Exception) {
            _wakeStatus.value = "Porcupine error: ${e.message}"
            log.error("Porcupine init failed: ${e.message}")
            null
        }
    }

    private fun sensitivity(mode: AudioMode) =
        if (mode == AudioMode.EARPHONE) settings.current.earphoneSensitivity else settings.current.phoneSensitivity

    /** Mic thread. */
    private fun onFrame(frame: ShortArray) {
        when (frameSink) {
            FrameSink.WAKE -> {
                preRoll.write(frame)
                if (engine?.process(frame) == true) {
                    frameSink = FrameSink.NONE
                    scope.launch { onWakeWord() }
                }
            }
            FrameSink.SHARED_STT -> sharedPipe?.offer(frame)
            FrameSink.NONE -> Unit
        }
    }

    private fun stopCapture() {
        frameSink = FrameSink.NONE
        capture.stop()
    }

    // ---------------------------------------------------------------- triggers

    private suspend fun onWakeWord() {
        if (!interaction.tryLock()) {
            // Something else (typed command, push-to-talk) owns the pipeline. If it has already
            // finished and we're idle again, keep feeding the wake engine instead of going deaf.
            if (_state.value == PipelineState.IDLE_LISTENING) frameSink = FrameSink.WAKE
            return
        }
        log.info("Wake word detected")
        runExclusive(locked = true) {
            _state.value = PipelineState.VERIFYING
            val check = verifier.verify(preRoll.snapshot(), 16_000)
            if (!check.accepted) {
                log.info("Speaker rejected (${check.engine}, %.2f)".format(check.confidence))
                return@runExclusive
            }
            voiceRequest(InputChannel.VOICE_WAKE_WORD, check)
        }
    }

    /** Widget mic, QS tile long-press, (M3) media-button long-press: listen without a wake word. */
    fun pushToTalk() {
        if (_state.value.isBusy) { tts.stop(); return }
        scope.launch {
            runExclusive(locked = false) {
                voiceRequest(InputChannel.VOICE_PUSH_TO_TALK, SpeakerCheck(1f, true, "push-to-talk"))
            }
        }
    }

    /** Every text channel lands here. Text that answers an open prompt is routed to it. */
    fun submitText(text: String, channel: InputChannel, shared: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty() && shared == null) return
        if (shared == null && prompts.answerText(clean)) {
            conversation.add(ChatMessage(ChatRole.USER, clean, channel))
            return
        }
        scope.launch {
            runExclusive(locked = false) {
                runConversation(UserInput.Typed(clean.ifEmpty { "Here is something I shared." }, shared), channel, 1f)
            }
        }
    }

    fun cancelCurrent() {
        tts.stop()
        currentJob?.cancel()
    }

    private suspend fun runExclusive(locked: Boolean, block: suspend () -> Unit) {
        if (!locked) interaction.lock()
        try {
            // SHARED recognizer audio after a wake word: keep the mic open so listen() can pipe
            // it straight into the recognizer. Everything else releases the mic now.
            val keepMicOpen = locked && capture.isRunning && settings.current.recognizerAudio == RecognizerAudio.SHARED
            if (keepMicOpen) frameSink = FrameSink.NONE else stopCapture()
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
            try { resumeIdle() } finally { interaction.unlock() }
        }
    }

    // ---------------------------------------------------------------- voice

    private suspend fun voiceRequest(channel: InputChannel, check: SpeakerCheck) {
        earcon.listening(micRouter.isHeadsetLinked)
        val heard = listen(channel, NO_SPEECH_MS, PipelineState.TRANSCRIBING)
        if (heard == null) {
            earcon.giveUp(micRouter.isHeadsetLinked)
            return
        }
        runConversation(UserInput.Speech(heard), channel, check.confidence)
    }

    /** One recognizer session. Returns N-best hypotheses, or null on silence/failure. */
    private suspend fun listen(channel: InputChannel, timeoutMs: Long, asState: PipelineState): List<Hypothesis>? {
        _state.value = asState
        _partial.value = ""
        val route = audioModes.state.value
        val preferred = if (route.mode == AudioMode.EARPHONE) micRouter.useHeadsetMic(route) else {
            micRouter.releaseHeadsetLink(); null
        }
        val shared = settings.current.recognizerAudio == RecognizerAudio.SHARED
        var pipe: SharedAudioPipe? = null
        if (shared) {
            pipe = SharedAudioPipe().also { sharedPipe = it }
            frameSink = FrameSink.SHARED_STT
            if (!capture.isRunning) {
                capture.start(AudioCapture.Config(16_000, 512, preferred, useEffects = route.mode == AudioMode.PHONE), ::onFrame)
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
                stopCapture()
                pipe?.close(); sharedPipe = null
            }
        }
        log.add(NovaEvent.Stage("stt", (System.nanoTime() - start) / 1_000_000))
        return when (result) {
            is SttResult.Heard -> {
                log.add(NovaEvent.Transcript(result.hypotheses.map { it.text }, result.hypotheses.map { it.confidence ?: -1f }, result.engine))
                result.hypotheses
            }
            SttResult.NoSpeech -> null
            is SttResult.Failed -> { log.error("Speech recognition: ${result.message}"); null }
        }
    }

    // ---------------------------------------------------------------- agent turn(s)

    private suspend fun runConversation(firstInput: UserInput, firstChannel: InputChannel, confidence: Float) {
        var input = firstInput
        var channel = firstChannel
        while (true) {
            val reply = agentTurn(input, channel, confidence)
            deliver(reply, channel)
            // Safety net for replies that end in a question without using ask_user.
            if (!channel.isVoice || !reply.trimEnd().endsWith("?")) return
            val heard = listen(InputChannel.VOICE_FOLLOW_UP, FOLLOW_UP_MS, PipelineState.FOLLOW_UP) ?: return
            input = UserInput.Speech(heard)
            channel = InputChannel.VOICE_FOLLOW_UP
        }
    }

    private suspend fun agentTurn(input: UserInput, channel: InputChannel, confidence: Float): String {
        _state.value = PipelineState.THINKING
        val mode = audioModes.mode
        log.add(NovaEvent.Channel(channel, mode.label, lockState.isDeviceLocked))
        if (channel.isText) {
            log.add(NovaEvent.AudioRoute("none (typed)", if (shouldSpeak(channel)) micRouter.describeOutput(audioModes.state.value) else "text only", channel.label))
        }
        conversation.add(ChatMessage(ChatRole.USER, input.display(), channel))
        val ctx = TurnContext(
            channel = channel,
            audioMode = mode,
            phoneLocked = lockState.isDeviceLocked,
            whisper = false,
            speakerConfidence = confidence,
            repliesSpoken = shouldSpeak(channel),
            places = places.places(),
            contacts = contacts.names(CONTACTS_IN_CONTEXT),
            apps = apps.list().map { it.label },
        )
        val start = System.nanoTime()
        val reply = agent.run(UserTurn.render(input, ctx), Host(channel, confidence))
        log.add(NovaEvent.Stage("agent total", (System.nanoTime() - start) / 1_000_000))
        return reply.text
    }

    private suspend fun deliver(text: String, channel: InputChannel) {
        conversation.add(ChatMessage(ChatRole.NOVA, text, channel))
        _lastReply.value = text
        if (shouldSpeak(channel)) speak(text)
    }

    private suspend fun speak(text: String) {
        _state.value = PipelineState.SPEAKING
        val mode = audioModes.mode
        val volume = if (mode == AudioMode.PHONE) settings.current.phoneTtsVolume else 1f
        val start = System.nanoTime()
        tts.speak(text, volume, voiceLink = micRouter.isHeadsetLinked)
        log.add(NovaEvent.Stage("tts", (System.nanoTime() - start) / 1_000_000))
    }

    /** Voice always gets a spoken reply; typed commands only in the modes the user enabled. */
    private fun shouldSpeak(channel: InputChannel): Boolean = when {
        channel.isVoice -> true
        audioModes.mode == AudioMode.EARPHONE -> settings.current.speakTextRepliesInEarphone
        else -> settings.current.speakTextRepliesInPhone
    }

    private suspend fun biasingStrings(): List<String> =
        (contacts.names(100) + apps.list().map { it.label } + places.places().map { it.name } + listOf("Nova", "cancel", "yes", "no"))
            .distinct()

    // ---------------------------------------------------------------- talking back mid-task

    private sealed class Reply {
        data class Voice(val hypotheses: List<Hypothesis>?) : Reply()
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

    private inner class Host(private val channel: InputChannel, private val confidence: Float) : InteractionHost {

        override fun policyContext() = PolicyContext(
            channel = channel,
            audioMode = audioModes.mode,
            deviceLocked = lockState.isDeviceLocked,
            speakerConfidence = confidence,
            whisper = false,
        )

        override suspend fun askUser(question: String): String? {
            conversation.add(ChatMessage(ChatRole.NOVA, question, channel))
            _lastReply.value = question
            val prompt = prompts.open(PendingPrompt.Question(question))
            try {
                if (channel.isVoice) {
                    speak(question)
                    return when (val r = voiceOrTap(prompt, FOLLOW_UP_MS)) {
                        is Reply.Voice -> r.hypotheses?.let {
                            conversation.add(ChatMessage(ChatRole.USER, it.first().text, InputChannel.VOICE_FOLLOW_UP))
                            UserTurn.renderSpeechAnswer(it)
                        }
                        is Reply.Typed -> (r.answer as? PromptAnswer.Text)?.text
                    }
                }
                if (shouldSpeak(channel)) speak(question)
                _state.value = PipelineState.FOLLOW_UP
                val answer = withTimeoutOrNull(TEXT_ANSWER_MS) { prompt.answer.await() }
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
                if (channel.isVoice) {
                    speak(prompt)
                    return when (val r = voiceOrTap(pending, FOLLOW_UP_MS)) {
                        is Reply.Voice -> r.hypotheses?.map { it.text }?.let(Replies::isYes) ?: false
                        is Reply.Typed -> r.answer == PromptAnswer.Yes
                    }
                }
                if (shouldSpeak(channel)) speak(prompt)
                _state.value = PipelineState.FOLLOW_UP
                return withTimeoutOrNull(TEXT_ANSWER_MS) { pending.answer.await() } == PromptAnswer.Yes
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
                        is Reply.Voice -> r.hypotheses?.map { it.text }?.let(Replies::isCancel) ?: false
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
        private const val CONTACTS_IN_CONTEXT = 200
    }
}
