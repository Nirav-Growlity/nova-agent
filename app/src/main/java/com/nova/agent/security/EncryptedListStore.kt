package com.nova.agent.security

import com.nova.agent.core.EventLog
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A list kept in one [SealedFile] (memory facts, routines). Every write waits for the first load, so
 * an early save can't replace the file with a near-empty list. A file that can't be decrypted
 * (tampered, or its Keystore key is gone) is set aside as `.bad`; one that can't be read for another
 * reason (I/O) is never overwritten until Nova restarts.
 */
class EncryptedListStore<T>(
    file: File,
    sealer: Sealer,
    scope: CoroutineScope,
    private val log: EventLog,
    private val io: CoroutineDispatcher,
    private val what: String,
    private val encode: (List<T>) -> String,
    /** Parses and keeps only valid entries (invalid ones are dropped on the next save). */
    decode: (String) -> List<T>,
) {
    private val file = SealedFile(file, sealer)
    private val lock = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    @Volatile private var unavailable = false
    private val _all = MutableStateFlow<List<T>>(emptyList())
    val all: StateFlow<List<T>> = _all

    init {
        scope.launch(io) {
            lock.withLock {
                _all.value = try {
                    this@EncryptedListStore.file.read()?.let(decode).orEmpty()
                } catch (e: GeneralSecurityException) {
                    log.error("$what can't be decrypted, set aside and starting fresh: ${e.javaClass.simpleName}")
                    runCatching { this@EncryptedListStore.file.quarantine() }
                    emptyList()
                } catch (e: Exception) {
                    log.error("$what unreadable right now (${e.javaClass.simpleName}); not saving until Nova restarts")
                    unavailable = true
                    emptyList()
                }
                loaded.complete(Unit)
            }
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    /** False when the file was there but couldn't be read: the empty list then means "unknown", not "none". */
    val isReadable: Boolean get() = !unavailable

    val current: List<T> get() = _all.value

    suspend fun update(change: (List<T>) -> List<T>) = withContext(io) {
        loaded.await()
        check(!unavailable) { "${what.lowercase()} couldn't be read, so Nova won't overwrite it. Restart Nova and try again" }
        lock.withLock {
            val before = _all.value
            val next = change(before)
            if (next !== before) {
                file.write(encode(next))
                _all.value = next
            }
        }
    }

    /** Empties the list and deletes the file. */
    suspend fun clear() = withContext(io) {
        loaded.await()
        lock.withLock {
            file.delete()
            unavailable = false
            _all.value = emptyList()
        }
    }
}
