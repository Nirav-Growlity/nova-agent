package com.nova.agent.reminders

import com.nova.agent.core.EventLog
import com.nova.agent.security.EncryptedListStore
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.Sealer
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/** The reminders still to come, encrypted with their own Keystore key. */
class ReminderStore(
    dir: File,
    scope: CoroutineScope,
    log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = EncryptedListStore(File(dir, FILE), sealer, scope, log, io, "Reminders", Reminders::encode, Reminders::decode)
    val all: StateFlow<List<Reminder>> = store.all

    /** False: the file couldn't be read, so an empty list means "unknown", not "none". */
    val isReadable: Boolean get() = store.isReadable

    suspend fun awaitLoaded() = store.awaitLoaded()

    /** False when there are already [Reminders.MAX]. */
    suspend fun add(reminder: Reminder): Boolean {
        var added = false
        store.update { list ->
            if (list.size >= Reminders.MAX) list else (list + reminder).also { added = true }
        }
        return added
    }

    suspend fun remove(ids: Set<String>) = store.update { list ->
        list.filterNot { it.id in ids }.let { if (it.size == list.size) list else it }
    }

    companion object {
        const val FILE = "memory/reminders.bin"
        const val KEY_ALIAS = "nova_reminders_v1"
    }
}
