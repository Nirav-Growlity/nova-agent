package com.nova.agent.context

import android.content.Context
import com.nova.agent.core.EventLog
import com.nova.agent.core.Fuzzy
import com.nova.agent.security.KeystoreCipher
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
 */
class CorrectionStore(context: Context, scope: CoroutineScope, private val log: EventLog) {
    private val file = File(context.filesDir, "memory/corrections.bin")
    private val cipher = KeystoreCipher("nova_memory_v1")
    private val lock = Mutex()
    private val _all = MutableStateFlow<List<Correction>>(emptyList())
    val all: StateFlow<List<Correction>> = _all

    init {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                _all.value = try {
                    if (file.exists()) Corrections.decode(cipher.decrypt(file.readBytes()).decodeToString()) else emptyList()
                } catch (e: Exception) {
                    log.error("Learned names unreadable, starting fresh: ${e.javaClass.simpleName}")
                    emptyList()
                }
            }
        }
    }

    fun aliases(kind: CorrectionKind): Map<String, String> = Corrections.aliases(_all.value, kind)

    suspend fun add(correction: Correction) = update { Corrections.add(it, correction) }

    suspend fun remove(correction: Correction) = update { list -> list - correction }

    private suspend fun update(change: (List<Correction>) -> List<Correction>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val next = change(_all.value)
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(cipher.encrypt(Corrections.encode(next).encodeToByteArray()))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            _all.value = next
        }
    }
}
