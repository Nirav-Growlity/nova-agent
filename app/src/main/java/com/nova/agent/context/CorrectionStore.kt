package com.nova.agent.context

import com.nova.agent.core.EventLog
import com.nova.agent.core.Fuzzy
import com.nova.agent.security.EncryptedListStore
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.Sealer
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

enum class CorrectionKind { CONTACT, PLACE }

/** "When I hear [heard], the user means [meant]", learned from "no, I said Shruti". */
data class Correction(val kind: CorrectionKind, val heard: String, val meant: String)

/** List rules and the file format. Pure, unit-tested. */
object Corrections {
    const val MAX = 100

    /** Adds or replaces (same kind + same heard), newest last, oldest dropped past [MAX]. */
    fun add(list: List<Correction>, new: Correction): List<Correction> =
        (list.filterNot { it.kind == new.kind && Fuzzy.compact(it.heard) == Fuzzy.compact(new.heard) } + new).takeLast(MAX)

    /** compact(heard) -> meant, for [NameMatcher]. */
    fun aliases(list: List<Correction>, kind: CorrectionKind): Map<String, String> =
        list.filter { it.kind == kind }.associate { Fuzzy.compact(it.heard) to it.meant }

    /** One correction per line: KIND <tab> heard <tab> meant. Tabs and newlines in names become spaces. */
    fun encode(list: List<Correction>): String =
        list.joinToString("\n") { "${it.kind.name}\t${clean(it.heard)}\t${clean(it.meant)}" }

    fun decode(text: String): List<Correction> = text.lines().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3) return@mapNotNull null
        val kind = CorrectionKind.entries.firstOrNull { it.name == parts[0] } ?: return@mapNotNull null
        if (parts[1].isBlank() || parts[2].isBlank()) null else Correction(kind, parts[1], parts[2])
    }

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]+"), " ").trim()
}

/**
 * Learned corrections, stored only on this phone and encrypted with their own Keystore key
 * (they reveal who the user talks to). Listed and deletable in Settings.
 *
 * Kept in an [EncryptedListStore]: right after a restart the file is still loading, so reads go
 * through [aliases], which waits for it, and a correction learned before the load finishes is added
 * to the loaded list instead of replacing the file. The file format is unchanged from v0.6 (the same
 * Keystore key and sealed text).
 */
class CorrectionStore(
    dir: File,
    scope: CoroutineScope,
    log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = EncryptedListStore(File(dir, FILE), sealer, scope, log, io, "Learned names", Corrections::encode, Corrections::decode)
    val all: StateFlow<List<Correction>> = store.all

    suspend fun awaitLoaded() = store.awaitLoaded()

    /** compact(heard) -> meant for [kind], once the file has loaded. */
    suspend fun aliases(kind: CorrectionKind): Map<String, String> {
        store.awaitLoaded()
        return Corrections.aliases(store.current, kind)
    }

    suspend fun add(correction: Correction) = store.update { Corrections.add(it, correction) }

    suspend fun remove(correction: Correction) = store.update { list -> list - correction }

    companion object {
        const val FILE = "memory/corrections.bin"
        const val KEY_ALIAS = "nova_memory_v1"
    }
}
