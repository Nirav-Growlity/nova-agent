package com.nova.agent.voice.stt

import android.os.ParcelFileDescriptor
import com.nova.agent.core.quietly
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * SHARED recognizer audio: Nova keeps its own AudioRecord (with headset routing and NS/AEC)
 * and streams PCM into SpeechRecognizer via EXTRA_AUDIO_SOURCE. No mic handoff, so the first
 * word after the wake word isn't clipped. Not every recognizer honours this extra; that's why
 * DIRECT is the default.
 */
class SharedAudioPipe {
    private val pipe = ParcelFileDescriptor.createPipe()
    val readSide: ParcelFileDescriptor = pipe[0]
    private val output = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
    private val queue = ArrayBlockingQueue<ShortArray>(200)
    @Volatile private var open = true

    private val writer = Thread({
        val bytes = ByteArray(2 * 2048)
        try {
            while (open || queue.isNotEmpty()) {
                val frame = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val buf = if (bytes.size >= frame.size * 2) bytes else ByteArray(frame.size * 2)
                for (i in frame.indices) {
                    buf[2 * i] = (frame[i].toInt() and 0xFF).toByte()
                    buf[2 * i + 1] = (frame[i].toInt() shr 8).toByte()
                }
                output.write(buf, 0, frame.size * 2)
            }
        } catch (_: IOException) {
            // Recognizer closed its end; that's the normal way this stream ends.
        } finally {
            quietly { output.close() }
        }
    }, "nova-stt-pipe").apply { start() }

    /** Called on the mic thread; never blocks. */
    fun offer(frame: ShortArray) { if (open) queue.offer(frame) }

    fun close() {
        open = false
        writer.join(300)
        quietly { readSide.close() }
    }
}
