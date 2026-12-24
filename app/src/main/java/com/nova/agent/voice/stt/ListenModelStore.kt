package com.nova.agent.voice.stt

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
 * Downloads, verifies and deletes the speech model files (≈130 MB).
 *
 * Each file streams to `<name>.part` while its SHA-256 is computed, and is renamed to its real
 * name only if size and hash match [ListenModel]. So "ready" is simply "all real names exist, in
 * full size" (a battery that dies can still cut a file short). A cancelled or failed download
 * keeps the files it finished. Plain HttpURLConnection: no extra dependency for three GETs.
 */
class ListenModelStore(context: Context, private val scope: CoroutineScope, private val log: EventLog) {

    sealed class State {
        data object Missing : State()
        data class Downloading(val doneBytes: Long, val totalBytes: Long) : State() {
            val fraction: Float get() = if (totalBytes == 0L) 0f else doneBytes.toFloat() / totalBytes
        }
        data object Ready : State()
        data class Failed(val message: String) : State()
    }

    /** The paths sherpa-onnx needs. */
    data class Paths(val encoder: String, val decoder: String, val joiner: String, val tokens: String)

    private val models = File(context.noBackupFilesDir, "models")
    private val dir = File(models, ListenModel.folder)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(if (allPresent()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    val isReady: Boolean get() = _state.value == State.Ready

    fun paths(): Paths? = if (!isReady) null else Paths(
        encoder = fileFor(ListenModel.ENCODER).path,
        decoder = fileFor(ListenModel.DECODER).path,
        joiner = fileFor(ListenModel.JOINER).path,
        tokens = fileFor(ListenModel.TOKENS).path,
    )

    /**
     * Whoever downloaded the Whisper model this one replaces already said yes to a speech model of
     * this size: it is swapped on Wi-Fi without another question. Until then nothing uses the old files.
     */
    fun replaceOldModel() {
        val old = models.listFiles { f -> f.isDirectory && f.name.startsWith(OLD_PREFIX) }.orEmpty()
        if (old.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            if (!isReady) {
                val network = connectivity.activeNetwork ?: return@launch
                if (connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true) return@launch
                download(only = network) // never on over mobile data if the Wi-Fi drops
                job?.join()
            }
            if (isReady) {
                old.forEach { it.deleteRecursively() }
                log.info("Old Whisper model removed; Nova listens with ${ListenModel.TITLE} now")
            }
        }
    }

    /**
     * Starts (or resumes) the download in the app scope, so leaving the screen doesn't stop it.
     * [only]: the one network it may use.
     */
    fun download(only: Network? = null) {
        if (job?.isActive == true || isReady) return
        job = scope.launch(Dispatchers.IO) {
            try {
                dir.mkdirs()
                ListenModel.FILES.filterNot(::complete).forEach { fileFor(it).delete() }
                var done = ListenModel.FILES.filter(::complete).sumOf { it.bytes }
                val needed = ListenModel.totalBytes - done + SPARE_BYTES
                if (dir.usableSpace < needed) throw IOException("Not enough free space: ${needed / 1_000_000} MB needed")
                _state.value = State.Downloading(done, ListenModel.totalBytes)
                for (file in ListenModel.FILES) {
                    if (complete(file)) continue
                    val base = done
                    fetch(file, only) { bytes -> _state.value = State.Downloading(base + bytes, ListenModel.totalBytes) }
                    done += file.bytes
                }
                if (allPresent()) {
                    _state.value = State.Ready
                    log.info("Speech model ready (${ListenModel.TITLE})")
                } else {
                    _state.value = State.Failed("Some files are missing after download")
                }
            } catch (e: IOException) {
                _state.value = State.Failed(e.message ?: "Download failed")
                log.error("Speech model download failed: ${e.message}")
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
        log.info("Speech model deleted")
    }

    /** Tries each source; the checksum makes them equally good. */
    private suspend fun fetch(file: ListenModel.File, only: Network?, onProgress: (Long) -> Unit) {
        for ((i, source) in ListenModel.SOURCES.withIndex()) {
            try {
                return fetch(file, source, only, onProgress)
            } catch (e: IOException) {
                if (i == ListenModel.SOURCES.lastIndex) throw e
                log.info("Speech model: ${e.message}; trying another copy")
            }
        }
    }

    private suspend fun fetch(file: ListenModel.File, source: ListenModel.Source, only: Network?, onProgress: (Long) -> Unit) {
        val part = File(dir, file.name + PART)
        val url = URL(ListenModel.url(file, source))
        val connection = (only?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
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

    private fun fileFor(file: ListenModel.File) = File(dir, file.name)

    private fun complete(file: ListenModel.File) = fileFor(file).let { it.isFile && it.length() == file.bytes }

    private fun allPresent() = ListenModel.FILES.all(::complete)

    private companion object {
        const val PART = ".part"
        const val OLD_PREFIX = "whisper-"
        const val REPORT_EVERY = 512 * 1024L
        const val SPARE_BYTES = 20_000_000L
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
