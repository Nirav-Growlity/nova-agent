package com.nova.agent.voice.tts

import com.nova.agent.core.EventLog
import com.nova.agent.voice.whisper.toHex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Downloads, verifies and deletes the speaking-voice model (≈139 MB).
 *
 * Same rules as the Whisper store: a file streams to `<name>.part` and gets its real name only
 * once its size and SHA-256 match, so "ready" is simply "all real names exist". Unlike there, a
 * cancelled or dropped download keeps its `.part` and continues from that byte next time (the
 * biggest file here is 75 MB). A part that fails its checksum is thrown away.
 */
class NovaVoiceStore(
    private val dir: File,
    private val scope: CoroutineScope,
    private val log: EventLog,
    private val files: List<NovaVoiceModel.File> = NovaVoiceModel.FILES,
    private val url: (NovaVoiceModel.File) -> String = NovaVoiceModel::url,
) {
    sealed class State {
        data object Missing : State()
        data class Downloading(val doneBytes: Long, val totalBytes: Long) : State() {
            val fraction: Float get() = if (totalBytes == 0L) 0f else doneBytes.toFloat() / totalBytes
        }
        data object Ready : State()
        data class Failed(val message: String) : State()
    }

    private val total = files.sumOf { it.bytes }
    private val _state = MutableStateFlow(if (allPresent()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    val isReady: Boolean get() = _state.value == State.Ready

    fun path(file: NovaVoiceModel.File): String = fileFor(file).path

    /** Starts (or resumes) the download in the app scope, so leaving the screen doesn't stop it. */
    fun download() {
        if (job?.isActive == true || isReady) return
        job = scope.launch(Dispatchers.IO) {
            try {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("couldn't create the model folder")
                var done = files.filter(::isPresent).sumOf { it.bytes }
                _state.value = State.Downloading(done, total)
                for (file in files) {
                    if (isPresent(file)) continue
                    val base = done
                    fetch(file) { bytes -> _state.value = State.Downloading(base + bytes, total) }
                    done += file.bytes
                }
                _state.value = State.Ready
                log.info("Speaking voice ready (${NovaVoiceModel.TITLE})")
            } catch (e: IOException) {
                coroutineContext.ensureActive() // cancelling can surface as a closed socket
                _state.value = State.Failed(e.message ?: "Download failed")
                log.error("Speaking voice download failed: ${e.message}")
            } finally {
                if (_state.value is State.Downloading) _state.value = State.Missing // cancelled
            }
        }
    }

    fun cancel() { job?.cancel() }

    /** Call through [NovaVoice.deleteModel], which makes sure nothing is loading these files. */
    suspend fun delete() {
        job?.cancel()
        job?.join()
        _state.value = State.Missing
        withContext(Dispatchers.IO) { dir.deleteRecursively() }
        log.info("Speaking voice deleted")
    }

    private suspend fun fetch(file: NovaVoiceModel.File, onProgress: (Long) -> Unit) {
        val part = File(dir, file.name + PART)
        val digest = MessageDigest.getInstance("SHA-256")
        val have = resumeFrom(part.length(), file.bytes)
        if (have == 0L) part.delete()
        var done = have
        if (have > 0) part.inputStream().use { input -> input.copyTo(digest) }
        if (have < file.bytes) {
            val connection = URL(url(file)).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true // Hugging Face redirects to its CDN (https → https)
            if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
            try {
                val append = when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_PARTIAL -> have > 0
                    HttpURLConnection.HTTP_OK -> false // the server ignored the range: start over
                    else -> throw IOException("${file.name}: HTTP $code")
                }
                if (!append) { digest.reset(); done = 0 }
                onProgress(done)
                connection.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReport = done
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            if (done > file.bytes) { part.delete(); throw IOException("${file.name}: larger than expected") }
                            if (done - lastReport >= REPORT_EVERY) { onProgress(done); lastReport = done }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        if (done != file.bytes) throw IOException("${file.name}: the connection dropped at $done of ${file.bytes} bytes")
        if (digest.digest().toHex() != file.sha256) { part.delete(); throw IOException("${file.name}: checksum mismatch") }
        if (!part.renameTo(fileFor(file))) throw IOException("${file.name}: couldn't save")
        onProgress(done)
    }

    private fun java.io.InputStream.copyTo(digest: MessageDigest) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return
            digest.update(buffer, 0, n)
        }
    }

    private fun fileFor(file: NovaVoiceModel.File) = File(dir, file.name)

    private fun isPresent(file: NovaVoiceModel.File) = fileFor(file).let { it.isFile && it.length() == file.bytes }

    private fun allPresent() = files.all(::isPresent)

    companion object {
        private const val PART = ".part"
        private const val REPORT_EVERY = 512 * 1024L

        /** How many bytes of a leftover part to keep: all of them, unless it can't be ours. */
        internal fun resumeFrom(partBytes: Long, fileBytes: Long): Long = if (partBytes in 1..fileBytes) partBytes else 0L
    }
}
