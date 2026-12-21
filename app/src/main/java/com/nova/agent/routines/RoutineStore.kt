package com.nova.agent.routines

import com.nova.agent.core.EventLog
import com.nova.agent.security.EncryptedListStore
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.Sealer
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/**
 * The user's routines (M6), encrypted with their own Keystore key. Routines are re-validated when
 * loaded (structure only), so a tampered or outdated file can't bring in a step that isn't allowed;
 * the runner checks the allowlist again anyway.
 */
class RoutineStore(
    dir: File,
    scope: CoroutineScope,
    private val log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = EncryptedListStore(File(dir, FILE), sealer, scope, log, io, "Routines", Routines::encode, ::decodeValid)
    val all: StateFlow<List<Routine>> = store.all

    suspend fun awaitLoaded() = store.awaitLoaded()

    fun routines(): List<Routine> = store.current

    /**
     * Validates against [env] and saves (new or edited, by id). Returns the problems, or empty
     * when it was saved.
     */
    suspend fun save(routine: Routine, env: RoutineEnv): List<RoutineRules.Problem> {
        val withId = if (routine.id.isBlank()) routine.copy(id = UUID.randomUUID().toString()) else routine
        var problems = emptyList<RoutineRules.Problem>()
        // Checked inside the store's lock, so two saves at once can't both pass the cap or the unique name.
        store.update { list ->
            if (list.none { it.id == withId.id } && list.size >= RoutineRules.MAX_ROUTINES) {
                problems = listOf(RoutineRules.Problem(null, "You can have at most ${RoutineRules.MAX_ROUTINES} routines."))
                return@update list
            }
            when (val v = RoutineRules.validate(withId, list, env)) {
                is RoutineRules.Result.Invalid -> { problems = v.problems; list }
                is RoutineRules.Result.Valid -> {
                    val i = list.indexOfFirst { it.id == v.routine.id }
                    if (i >= 0) list.toMutableList().also { it[i] = v.routine } else list + v.routine
                }
            }
        }
        return problems
    }

    /** Moves the routine with [id] to [index] (the Routines screen's order is the store's order). */
    suspend fun move(id: String, index: Int) = store.update { list ->
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) list else list.toMutableList().apply { add(index.coerceIn(0, size - 1), removeAt(from)) }
    }

    suspend fun delete(id: String) = store.update { list -> list.filterNot { it.id == id } }

    private fun decodeValid(text: String): List<Routine> {
        val kept = mutableListOf<Routine>()
        for (r in Routines.decode(text)) {
            when (val v = RoutineRules.validate(r, kept, RoutineEnv.STRUCTURE_ONLY)) {
                is RoutineRules.Result.Valid -> kept += v.routine
                is RoutineRules.Result.Invalid -> log.error("Routine \"${r.name}\" dropped on load: ${v.problems.joinToString { it.message }}")
            }
        }
        return kept
    }

    companion object {
        const val FILE = "memory/routines.bin"
        const val KEY_ALIAS = "nova_routines_v1"
    }
}
