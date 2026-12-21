package com.nova.agent.context

import com.nova.agent.core.EventLog
import com.nova.agent.security.EncryptedListStore
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.Sealer
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/**
 * Remembered places, people and preferences (M6). Stored only on this phone, encrypted with their
 * own Keystore key, in app storage that is excluded from backup and device transfer.
 */
class MemoryStore(
    dir: File,
    scope: CoroutineScope,
    log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = EncryptedListStore(File(dir, FILE), sealer, scope, log, io, "Memory", Facts::encode, Facts::decode)
    val all: StateFlow<List<Fact>> = store.all

    suspend fun awaitLoaded() = store.awaitLoaded()

    /** False when memory couldn't be read this run; callers must not treat it as "nothing remembered". */
    val isReadable: Boolean get() = store.isReadable

    fun facts(): List<Fact> = store.current

    fun places(): List<SavedPlace> = Facts.places(store.current)

    fun contactAliases(): Map<String, String> = Facts.contactAliases(store.current)

    fun preference(preference: Preference): String? = Facts.preference(store.current, preference)

    suspend fun put(fact: Fact) = store.update { Facts.upsert(it, fact) }

    suspend fun remove(fact: Fact) = store.update { list -> list.filterNot { it == fact } }

    /** Settings editor: [new] takes [old]'s place (and replaces any other fact with [new]'s key). */
    suspend fun replace(old: Fact, new: Fact) = store.update { list -> Facts.upsert(list.filterNot { it == old }, new) }

    /** "Forget everything": empties memory and deletes the file. */
    suspend fun clear() = store.clear()

    companion object {
        const val FILE = "memory/facts.bin"
        const val KEY_ALIAS = "nova_facts_v1"
    }
}
