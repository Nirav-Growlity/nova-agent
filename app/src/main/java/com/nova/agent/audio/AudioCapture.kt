package com.nova.agent.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import com.nova.agent.core.EventLog
import com.nova.agent.core.quietly
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Nova's own microphone stream (16 kHz mono PCM16, the format the wake word and voice check need).
 * Frames are delivered on a dedicated thread. Only one capture runs at a time; the pipeline
 * stops it before SpeechRecognizer opens the mic (unless SHARED recognizer audio is on).
 */
class AudioCapture(
    private val audioManager: AudioManager,
    private val log: EventLog,
) {
    data class Config(
        val sampleRate: Int,
        val frameLength: Int,
        val preferredDevice: AudioDeviceInfo?,
        /** Phone mode: attach NoiseSuppressor / AcousticEchoCanceler when the device has them. */
        val useEffects: Boolean,
    )

    fun interface FrameListener { fun onFrame(frame: ShortArray) }

    /** One flag per capture run, so a slow-to-exit old thread can't stop a newer run. */
    @Volatile private var run: AtomicBoolean? = null
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    /** Set when another app (e.g. a system hotword) has taken the mic and we only get silence. */
    @Volatile var silenced: Boolean = false
        private set

    val isRunning: Boolean get() = run?.get() == true
    /** AudioDeviceInfo.TYPE_* of the mic actually in use, or null before routing settles. */
    val routedDeviceType: Int? get() = record?.routedDevice?.type
    val routedDeviceName: String
        get() = record?.routedDevice?.let { "${MicRouter.typeName(it.type)} (${it.productName})" } ?: "unknown"
    val effectsDescription: String
        get() = listOfNotNull(
            noiseSuppressor?.let { "NS" }, echoCanceler?.let { "AEC" }
        ).joinToString("+").ifEmpty { "none" }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked before the service starts listening.
    fun start(config: Config, onDied: () -> Unit = {}, listener: FrameListener) {
        stop()
        val minBuffer = AudioRecord.getMinBufferSize(config.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferBytes = maxOf(minBuffer, config.frameLength * 2 * 8)
        val rec = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(config.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("AudioRecord failed to initialise")
        }
        // Owned from here on, so stop() releases the record, effects and callback if a step fails.
        record = rec
        try {
            config.preferredDevice?.let { rec.setPreferredDevice(it) }
            if (config.useEffects) attachEffects(rec.audioSessionId)
            watchSilencing(rec)
            rec.startRecording()
        } catch (e: Exception) {
            stop()
            throw e
        }
        val alive = AtomicBoolean(true)
        run = alive
        thread = Thread({
            val frame = ShortArray(config.frameLength)
            while (alive.get()) {
                var read = 0
                while (read < frame.size && alive.get()) {
                    val n = rec.read(frame, read, frame.size - read)
                    if (n < 0) {
                        // False if stop() got here first: that is a normal end, not a dead mic.
                        if (alive.getAndSet(false)) { log.error("Mic stopped (error $n)"); onDied() }
                        break
                    }
                    read += n
                }
                if (alive.get() && read == frame.size) listener.onFrame(frame.copyOf())
            }
        }, "nova-mic").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        run?.set(false)
        run = null
        // stop() first: it unblocks a read() that would otherwise hold the thread past the join.
        record?.let { quietly { it.stop() } }
        thread?.join(500)
        thread = null
        recordingCallback?.let { audioManager.unregisterAudioRecordingCallback(it) }
        recordingCallback = null
        noiseSuppressor?.release(); noiseSuppressor = null
        echoCanceler?.release(); echoCanceler = null
        record?.release()
        record = null
        silenced = false
    }

    private fun attachEffects(sessionId: Int) {
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
    }

    /** Android silently feeds zeros when a privileged client (e.g. "Hey Google") takes the mic. */
    private fun watchSilencing(rec: AudioRecord) {
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
                if (mine.isClientSilenced != silenced) {
                    silenced = mine.isClientSilenced
                    log.info(if (silenced) "Mic silenced by another app (system hotword or call?)" else "Mic access restored")
                }
            }
        }
        audioManager.registerAudioRecordingCallback(cb, Handler(Looper.getMainLooper()))
        recordingCallback = cb
    }
}
