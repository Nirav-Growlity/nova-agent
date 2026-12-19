package com.nova.agent.voice.whisper

import android.content.Context
import com.nova.agent.core.EventLog
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Downloads, verifies and deletes the Whisper model files (≈99 MB).
 *
 * Each file streams to `<name>.part` while its SHA-256 is computed, and is renamed to its real
 * name only if size and hash match [WhisperModel]. So a file under its real name is always a
 * verified one, and "ready" is simply "all real names exist". A cancelled or failed download
 * keeps the files it finished. Plain HttpURLConnection: no extra dependency for three GETs.
 */
class WhisperModelStore(context: Context, private val scope: CoroutineScope, private val log: EventLog) {

    sealed class State {
        data object Missing : State()
        data class Downloading(val doneBytes: Long, val totalBytes: Long) : State() {
            val fraction: Float get() = if (totalBytes == 0L) 0f else doneBytes.toFloat() / totalBytes
        }
        data object Ready : State()
        data class Failed(val message: String) : State()
    }

    /** The three paths sherpa-onnx needs. */
    data class Paths(val encoder: String, val decoder: String, val tokens: String)

    private val dir = File(context.noBackupFilesDir, "models/${WhisperModel.folder}")
    private val _state = MutableStateFlow(if (allPresent()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    val isReady: Boolean get() = _state.value == State.Ready

    fun paths(): Paths? = if (!isReady) null else Paths(
        encoder = fileFor(WhisperModel.ENCODER).path,
        decoder = fileFor(WhisperModel.DECODER).path,
        tokens = fileFor(WhisperModel.TOKENS).path,
    )

    /** Starts (or resumes) the download in the app scope, so leaving the screen doesn't stop it. */
    fun download() {
        if (job?.isActive == true || isReady) return
        job = scope.launch(Dispatchers.IO) {
            try {
                dir.mkdirs()
                var done = WhisperModel.FILES.filter { fileFor(it).exists() }.sumOf { it.bytes }
                _state.value = State.Downloading(done, WhisperModel.totalBytes)
                for (file in WhisperModel.FILES) {
                    if (fileFor(file).exists()) continue
                    val base = done
                    fetch(file) { bytes -> _state.value = State.Downloading(base + bytes, WhisperModel.totalBytes) }
                    done += file.bytes
                }
                if (allPresent()) {
                    _state.value = State.Ready
                    log.info("Whisper model ready (${WhisperModel.TITLE})")
                } else {
                    _state.value = State.Failed("Some files are missing after download")
                }
            } catch (e: IOException) {
                _state.value = State.Failed(e.message ?: "Download failed")
                log.error("Whisper model download failed: ${e.message}")
            } finally {
                if (_state.value is State.Downloading) _state.value = State.Missing // cancelled
                dir.listFiles { f -> f.name.endsWith(PART) }?.forEach { it.delete() }
            }
        }
    }

    fun cancel() { job?.cancel() }

    suspend fun delete() {
        job?.cancel()
        job?.join()
        withContext(Dispatchers.IO) { dir.deleteRecursively() }
        _state.value = State.Missing
        log.info("Whisper model deleted")
    }

    private suspend fun fetch(file: WhisperModel.File, onProgress: (Long) -> Unit) {
        val part = File(dir, file.name + PART)
        val connection = URL(WhisperModel.url(file)).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true // Hugging Face redirects to its CDN (https → https)
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("${file.name}: HTTP $code")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        total += n
                        if (total > file.bytes) throw IOException("${file.name}: larger than expected")
                        if (total - lastReport >= REPORT_EVERY) { onProgress(total); lastReport = total }
                    }
                }
            }
            if (total != file.bytes) throw IOException("${file.name}: got $total bytes, expected ${file.bytes}")
            val hash = digest.digest().toHex()
            if (hash != file.sha256) throw IOException("${file.name}: checksum mismatch")
            if (!part.renameTo(fileFor(file))) throw IOException("${file.name}: couldn't save")
            onProgress(total)
        } finally {
            connection.disconnect()
            part.delete()
        }
    }

    private fun fileFor(file: WhisperModel.File) = File(dir, file.name)

    private fun allPresent() = WhisperModel.FILES.all { fileFor(it).let { f -> f.isFile && f.length() == it.bytes } }

    private companion object {
        const val PART = ".part"
        const val REPORT_EVERY = 512 * 1024L
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
