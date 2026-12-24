package com.nova.agent.voice.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The downloaded speaking voice (sherpa-onnx, Supertonic 3).
 *
 * Native memory follows the same rules as OnDeviceSpeechToText: the model loads on first use,
 * and loading, synthesizing, freeing and deleting all hold one mutex, so it is never freed (or its
 * files removed) under running native code. Synthesis can't be interrupted, so it runs in the app
 * scope: a cancelled reply goes silent at once while the piece being made finishes unheard. The
 * model is freed after [IDLE_MS] without speech.
 */
class NovaVoice(private val models: NovaVoiceStore, private val scope: CoroutineScope, private val log: EventLog) {

    /**
     * Speech that couldn't be finished; [next] is the first piece that wasn't played. [voiceFailed]
     * is false when the voice was fine and the sound output (say, earbuds going away) wasn't.
     */
    class Interrupted(val next: Int, message: String, val voiceFailed: Boolean = true) : Exception(message)

    private class Audio(val samples: FloatArray, val sampleRate: Int)

    private val lock = Mutex()
    private var engine: OfflineTts? = null
    private var idle: Job? = null
    /** Drops to [FAST_STEPS] for good (until Nova restarts) once this phone proves slow. */
    private var steps = BEST_STEPS
    /** One slow piece can be anything else keeping the phone busy, like understanding speech. */
    private var slowPieces = 0

    /** Silent but not stopped ([hold]). */
    private val held = MutableStateFlow(false)

    /** Pauses what is being said, or goes on with it. */
    fun hold(on: Boolean) { held.value = on }

    /** Loads the model ahead of time (while Claude is still thinking). */
    fun warmUp() {
        if (!models.isReady) return
        scope.launch(Dispatchers.Default) {
            try {
                lock.withLock { load() }
                freeWhenIdle()
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                log.error("Speaking voice failed to load: ${e.message}")
            }
        }
    }

    /**
     * Plays [pieces] in order, making the next while one plays. Returns when the last has been
     * heard; cancel to cut the sound at once. A slow phone only means a later start or a pause:
     * the voice never changes for that. Throws [Interrupted] when the voice fails or is stuck
     * ([STUCK_MS]), so the caller can finish in another voice.
     */
    suspend fun speak(pieces: List<String>, voice: SpeakingVoice, volume: Float, attributes: AudioAttributes) = coroutineScope {
        val start = System.nanoTime()
        // A stopped reply's last piece can't be interrupted; its time doesn't count against this one.
        withTimeoutOrNull(STUCK_MS) { making?.join(); true } ?: throw Interrupted(0, "is stuck")
        val ready = Channel<Audio>(capacity = 1)
        val maker = launch {
            try {
                for (piece in pieces) ready.send(synthesize(piece, voice))
                ready.close()
            } catch (e: Throwable) { // native errors arrive as UnsatisfiedLinkError / RuntimeException
                ready.close(e)
                if (e is CancellationException) throw e
            }
        }
        var player: Player? = null
        try {
            for (i in pieces.indices) {
                // While earlier pieces still play, the listener isn't waiting yet.
                val patience = STUCK_MS + (player?.unheardMs() ?: 0L)
                val audio = try {
                    withTimeoutOrNull(patience) { ready.receive() }
                } catch (e: Throwable) {
                    coroutineContext.ensureActive()
                    // Let the pieces already queued be heard before another voice takes over.
                    player?.finish()
                    throw Interrupted(i, "failed: ${e.message}")
                }
                if (audio == null) { player?.finish(); throw Interrupted(i, "is stuck") }
                val out = player ?: try {
                    Player(audio.sampleRate, volume, attributes, held).also { player = it }
                } catch (e: RuntimeException) {
                    throw Interrupted(i, "no audio output: ${e.message}", voiceFailed = false)
                }
                if (i == 0) log.add(NovaEvent.Stage("tts first sound", (System.nanoTime() - start) / 1_000_000))
                if (!out.play(audio.samples)) throw Interrupted(if (out.heardAnything()) i else 0, "audio output stalled", voiceFailed = false)
            }
            player?.let { if (!it.finish()) throw Interrupted(if (it.heardAnything()) pieces.size else 0, "audio output stalled", voiceFailed = false) }
        } finally {
            maker.cancel()
            player?.close()
            freeWhenIdle()
        }
    }

    /** The newest piece being made, also after its reply was stopped. */
    @Volatile private var making: Job? = null

    private suspend fun synthesize(text: String, voice: SpeakingVoice): Audio {
        // Not a child of the caller: awaiting stops at once when cancelled, native code can't.
        val work = scope.async(Dispatchers.Default) {
            lock.withLock {
                val tts = load()
                val start = System.nanoTime()
                val config = GenerationConfig(sid = voice.sid ?: 0, speed = SPEED, numSteps = steps, extra = mapOf("lang" to "en"))
                val audio = tts.generateWithConfig(SpokenText.of(text), config)
                check(audio.samples.isNotEmpty() && audio.sampleRate > 0) { "no audio for this text" }
                val tookMs = (System.nanoTime() - start) / 1_000_000
                val lengthMs = audio.samples.size * 1000L / audio.sampleRate
                val rtf = tookMs / lengthMs.coerceAtLeast(1).toFloat()
                log.add(NovaEvent.Stage("tts synth (%.1f s of speech, RTF %.2f, %d steps)".format(lengthMs / 1000f, rtf, steps), tookMs))
                // Short pieces are always relatively slow; they say nothing about the phone.
                if (lengthMs >= 2_000) {
                    slowPieces = if (rtf > SLOW_RTF) slowPieces + 1 else 0
                    if (slowPieces >= 2) steps = FAST_STEPS
                }
                Audio(Samples.trimSilence(audio.samples, audio.sampleRate), audio.sampleRate)
            }
        }
        making = work
        try {
            return work.await()
        } finally {
            work.cancel() // a piece still waiting for the lock is never made
        }
    }

    /** Frees the native model. Waits for a running synthesis. */
    suspend fun release() = lock.withLock { free() }

    /** Frees the model and deletes its files, without a load slipping in between. */
    suspend fun deleteModel() = lock.withLock { free(); models.delete() }

    private fun free() {
        engine?.release()
        if (engine != null) log.info("Speaking voice unloaded")
        engine = null
    }

    @Synchronized
    private fun freeWhenIdle() {
        idle?.cancel()
        idle = scope.launch { delay(IDLE_MS); release() }
    }

    /** Hold [lock]. */
    private fun load(): OfflineTts {
        engine?.let { return it }
        check(models.isReady) { "the voice isn't downloaded" }
        val start = System.nanoTime()
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = models.path(NovaVoiceModel.DURATION),
                    textEncoder = models.path(NovaVoiceModel.TEXT_ENCODER),
                    vectorEstimator = models.path(NovaVoiceModel.ESTIMATOR),
                    vocoder = models.path(NovaVoiceModel.VOCODER),
                    ttsJson = models.path(NovaVoiceModel.CONFIG),
                    unicodeIndexer = models.path(NovaVoiceModel.INDEXER),
                    voiceStyle = mixedVoices().path,
                ),
                numThreads = THREADS,
                debug = false,
                provider = "cpu",
            ),
        )
        // No AssetManager: the model lives in app storage, not in the APK.
        return OfflineTts(config = config).also {
            engine = it
            log.add(NovaEvent.Stage("tts load", (System.nanoTime() - start) / 1_000_000))
        }
    }

    /** The model's voices plus Nova's blends, in one file next to the model (deleted with it). */
    private fun mixedVoices(): File {
        val own = File(models.path(NovaVoiceModel.VOICES))
        return File(own.parentFile, NovaVoiceModel.MIXED_VOICES).apply {
            writeBytes(VoiceBlend.append(own.readBytes(), SpeakingVoice.blends))
        }
    }

    /** One reply's audio output. Writes never block, so cancelling is noticed within [TICK_MS]. */
    private class Player(private val sampleRate: Int, volume: Float, attributes: AudioAttributes, private val held: MutableStateFlow<Boolean>) {
        private val track: AudioTrack
        private var written = 0L

        init {
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, sampleRate * 2 / 2)) // half a second
                .build()
            check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack didn't start" }
            // The default waits for a full buffer, which a short reply would never fill.
            track.setStartThresholdInFrames((sampleRate * GAP_MS / 1000 / 2).coerceIn(1, track.bufferSizeInFrames))
            track.setVolume(volume)
            track.play()
        }

        /** Queues one piece and the short pause after it. False = the output stopped taking audio. */
        suspend fun play(samples: FloatArray): Boolean = withContext(Dispatchers.Default) {
            val pcm = ShortArray(samples.size + sampleRate * GAP_MS / 1000)
            for (i in samples.indices) pcm[i] = (samples[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
            var at = 0
            var stuckMs = 0L
            while (at < pcm.size) {
                ensureActive()
                if (waitWhileHeld()) stuckMs = 0
                val n = track.write(pcm, at, pcm.size - at, AudioTrack.WRITE_NON_BLOCKING)
                if (n < 0) return@withContext false
                at += n
                written += n
                if (n > 0) { stuckMs = 0; continue }
                if (stuckMs >= STALL_MS) return@withContext false
                delay(TICK_MS)
                stuckMs += TICK_MS
            }
            true
        }

        /** Waits until everything queued has been played. False = it never was. */
        suspend fun finish(): Boolean {
            var left = unheardMs() + STALL_MS
            while (played() < written) {
                if (waitWhileHeld()) left = unheardMs() + STALL_MS
                if (left <= 0) return false
                delay(TICK_MS)
                left -= TICK_MS
            }
            return true
        }

        /** Silent for as long as someone may be talking over Nova. True if it was held. */
        private suspend fun waitWhileHeld(): Boolean {
            if (!held.value) return false
            track.pause() // keeps what is queued
            withTimeoutOrNull(HOLD_MS) { held.first { !it } } ?: run { held.value = false }
            track.play()
            return true
        }

        fun unheardMs(): Long = (written - played()) * 1000 / sampleRate

        fun heardAnything() = played() > 0

        private fun played(): Long = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

        fun close() {
            // pause + flush drops what is still queued; stop() would play it out.
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    companion object {
        /**
         * Longer than any piece can take (6 s for the longest on a Nord 6 at two thirds of its
         * speed), so this only catches a hang.
         */
        const val STUCK_MS = 30_000L
        private const val IDLE_MS = 3 * 60_000L
        private const val THREADS = 2
        private const val SPEED = 1.05f
        /** Refinement passes: more sounds cleaner and takes longer. 8 is what sherpa-onnx's Supertonic 3 example uses. */
        private const val BEST_STEPS = 8
        private const val FAST_STEPS = 5
        private const val SLOW_RTF = 0.6f
        private const val GAP_MS = 160
        private const val TICK_MS = 10L
        private const val STALL_MS = 2_000L
        /** Nobody needs longer to decide whether the user is talking; then speech goes on by itself. */
        private const val HOLD_MS = 6_000L
    }
}
