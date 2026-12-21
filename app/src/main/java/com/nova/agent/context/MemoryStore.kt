package com.nova.agent.context

import com.nova.agent.core.EventLog
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.SealedFile
import com.nova.agent.security.Sealer
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Remembered places, people and preferences (M6). Stored only on this phone, encrypted with their
 * own Keystore key, in app storage that is excluded from backup and device transfer. Every write
 * waits for the first load, so an early save can't replace the file with a near-empty list; a file
 * that can't be decrypted is set aside (`.bad`) rather than overwritten.
 */
class MemoryStore(
    dir: File,
    scope: CoroutineScope,
    private val log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val file = SealedFile(File(dir, FILE), sealer)
    private val lock = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    /** The file exists but couldn't be read for a reason other than decryption (I/O): never overwrite it. */
    @Volatile private var unavailable = false
    private val _all = MutableStateFlow<List<Fact>>(emptyList())
    val all: StateFlow<List<Fact>> = _all

    init {
        scope.launch(io) {
            lock.withLock {
                _all.value = try {
                    file.read()?.let(Facts::decode).orEmpty()
                } catch (e: GeneralSecurityException) {
                    // Tampered, or the Keystore key is gone: it can never be read again.
                    log.error("Memory can't be decrypted, set aside and starting fresh: ${e.javaClass.simpleName}")
                    runCatching { file.quarantine() }
                    emptyList()
                } catch (e: Exception) {
                    log.error("Memory unreadable right now (${e.javaClass.simpleName}); not saving until Nova restarts")
                    unavailable = true
                    emptyList()
                }
                loaded.complete(Unit)
            }
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    fun facts(): List<Fact> = _all.value

    fun places(): List<SavedPlace> = Facts.places(_all.value)

    fun contactAliases(): Map<String, String> = Facts.contactAliases(_all.value)

    fun preference(preference: Preference): String? = Facts.preference(_all.value, preference)

    suspend fun put(fact: Fact) = update { Facts.upsert(it, fact) }

    suspend fun remove(fact: Fact) = update { list -> list.filterNot { it == fact } }

    /** Settings editor: [new] takes [old]'s place (and replaces any other fact with [new]'s key). */
    suspend fun replace(old: Fact, new: Fact) = update { list -> Facts.upsert(list.filterNot { it == old }, new) }

    /** "Forget everything": empties memory and deletes the file. */
    suspend fun clear() = withContext(io) {
        loaded.await()
        lock.withLock {
            file.delete()
            unavailable = false
            _all.value = emptyList()
        }
    }

    private suspend fun update(change: (List<Fact>) -> List<Fact>) = withContext(io) {
        loaded.await()
        check(!unavailable) { "memory couldn't be read, so Nova won't overwrite it. Restart Nova and try again" }
        lock.withLock {
            val next = change(_all.value)
            file.write(Facts.encode(next))
            _all.value = next
        }
    }

    companion object {
        const val FILE = "memory/facts.bin"
        const val KEY_ALIAS = "nova_facts_v1"
    }
}
