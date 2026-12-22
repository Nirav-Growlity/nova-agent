package com.nova.agent.voice.tts

import com.nova.agent.core.EventLog
import com.nova.agent.voice.whisper.toHex
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model store against a real local HTTP server. */
class NovaVoiceStoreTest {
    private val dir: File = File(Files.createTempDirectory("nova-voice").toFile(), "model")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val content = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val small = "config".encodeToByteArray()

    /** Range headers seen, "" for a request without one. */
    private val ranges = CopyOnWriteArrayList<String>()
    @Volatile private var honourRange = true
    @Volatile private var dropAfter = Int.MAX_VALUE
    @Volatile private var status = 200

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val serving = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            socket.use { s ->
                runCatching {
                    val lines = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                    val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter(':')?.trim().orEmpty()
                    ranges += range
                    val body = if (lines.first().contains("/big")) content else small
                    val from = if (honourRange && range.isNotEmpty()) range.substringAfter('=').substringBefore('-').toInt() else 0
                    val code = if (status != 200) status else if (from > 0) 206 else 200
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 $code X\r\nContent-Length: ${body.size - from}\r\nConnection: close\r\n\r\n".encodeToByteArray())
                    out.write(body, from, minOf(body.size - from, dropAfter))
                    out.flush()
                }
            }
        }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    private val big = NovaVoiceModel.File("big", content.size.toLong(), sha(content))
    private val config = NovaVoiceModel.File("small", small.size.toLong(), sha(small))

    private fun store(vararg files: NovaVoiceModel.File = arrayOf(big, config)) =
        NovaVoiceStore(dir, scope, EventLog(), files.toList()) { "http://127.0.0.1:${server.localPort}/${it.name}" }

    private fun NovaVoiceStore.downloadAndWait(): NovaVoiceStore.State = runBlocking {
        download()
        withTimeout(20_000) {
            state.first { it is NovaVoiceStore.State.Downloading || it is NovaVoiceStore.State.Ready }
            state.first { it !is NovaVoiceStore.State.Downloading }
        }
    }

    @After fun close() { server.close(); scope.cancel(); dir.parentFile?.deleteRecursively() }

    @Test fun `downloads, verifies and is ready again after a restart, then deletes`() {
        val store = store()
        assertEquals(NovaVoiceStore.State.Missing, store.state.value)
        assertEquals(NovaVoiceStore.State.Ready, store.downloadAndWait())
        assertArrayEquals(content, File(store.path(big)).readBytes())
        val again = store()
        assertTrue(again.isReady)
        runBlocking { again.delete() }
        assertFalse(dir.exists())
        assertFalse(store().isReady)
    }

    @Test fun `a dropped download continues where it stopped`() {
        dropAfter = 100_000
        assertTrue(store().downloadAndWait() is NovaVoiceStore.State.Failed)
        val kept = File(dir, "big.part").length()
        assertEquals(100_000L, kept)
        dropAfter = Int.MAX_VALUE
        val store = store() // as after an app restart
        assertEquals(NovaVoiceStore.State.Ready, store.downloadAndWait())
        assertEquals(listOf("", "bytes=100000-", ""), ranges)
        assertArrayEquals(content, File(store.path(big)).readBytes())
    }

    @Test fun `a server that ignores the range starts the file over`() {
        dir.mkdirs()
        File(dir, "big.part").writeBytes(content.copyOf(5_000))
        honourRange = false
        val store = store()
        assertEquals(NovaVoiceStore.State.Ready, store.downloadAndWait())
        assertArrayEquals(content, File(store.path(big)).readBytes())
    }

    @Test fun `a complete part left behind is checked, not downloaded again`() {
        dir.mkdirs()
        File(dir, "big.part").writeBytes(content)
        assertEquals(NovaVoiceStore.State.Ready, store().downloadAndWait())
        assertEquals(listOf(""), ranges) // only the small file
    }

    @Test fun `a wrong file is rejected and thrown away, so a retry is clean`() {
        dir.mkdirs()
        File(dir, "big.part").writeBytes(ByteArray(5_000) { 9 }) // tampered or from another file
        val store = store()
        val failed = store.downloadAndWait()
        assertTrue(failed.toString(), failed is NovaVoiceStore.State.Failed && "checksum" in failed.message)
        assertFalse(File(dir, "big.part").exists())
        assertFalse(File(dir, "big").exists())
        assertEquals(NovaVoiceStore.State.Ready, runBlocking { store.download(); withTimeout(20_000) { store.state.first { it is NovaVoiceStore.State.Ready } } })
    }

    @Test fun `server errors are reported`() {
        status = 503
        val failed = store().downloadAndWait()
        assertTrue(failed.toString(), failed is NovaVoiceStore.State.Failed && "503" in failed.message)
    }

    @Test fun `a truncated model file is not ready`() {
        assertEquals(NovaVoiceStore.State.Ready, store().downloadAndWait())
        File(dir, "big").writeBytes(content.copyOf(10))
        assertFalse(store().isReady)
    }

    @Test fun `leftover parts are resumed only when they can be ours`() {
        assertEquals(0L, NovaVoiceStore.resumeFrom(0, 100))
        assertEquals(40L, NovaVoiceStore.resumeFrom(40, 100))
        assertEquals(100L, NovaVoiceStore.resumeFrom(100, 100))
        assertEquals(0L, NovaVoiceStore.resumeFrom(101, 100))
    }
}
