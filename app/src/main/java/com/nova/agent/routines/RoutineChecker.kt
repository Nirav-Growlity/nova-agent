package com.nova.agent.routines

import com.nova.agent.apps.InstalledApps
import com.nova.agent.context.ContactsSource
import com.nova.agent.tools.ToolRegistry
import java.time.ZonedDateTime

/**
 * The one save path for a routine, shared by Settings and `create_routine`: RoutineRules against the
 * phone's real apps and contacts, then every step planned with its real tool ([RoutinePlanCheck]),
 * then the store, which validates again under its lock.
 */
class RoutineChecker(
    private val store: RoutineStore,
    private val apps: InstalledApps,
    private val contacts: ContactsSource,
    /** Lazy: create_routine is itself one of the tools. */
    private val tools: () -> ToolRegistry,
    /** Remembered place names (memory), for arrival and leaving triggers. */
    private val places: suspend () -> List<String> = { emptyList() },
    /** Places whose location is set (Facts.matchKey of the name). */
    private val pinned: suspend () -> Set<String> = { emptySet() },
) {
    suspend fun env(): RoutineEnv {
        val all = contacts.contacts()
        return RoutineEnv(
            apps = apps.list(),
            // One entry per contact, so two people with the same name are caught.
            contactNames = all.map { it.name },
            phones = all.groupBy({ it.name }, { it.phones }).mapValues { (_, p) -> p.flatten() },
            savingAt = ZonedDateTime.now(),
            places = places(),
            pinnedPlaces = pinned(),
        )
    }

    /** The normalised routine, or the problems with it. Saves nothing. */
    suspend fun check(routine: Routine, env: RoutineEnv): RoutineRules.Result {
        store.awaitLoaded()
        return when (val v = RoutineRules.validate(routine, store.routines(), env)) {
            is RoutineRules.Result.Invalid -> v
            is RoutineRules.Result.Valid -> {
                val registry = tools()
                val planned = RoutinePlanCheck.problems(v.routine) { registry[it] }
                if (planned.isEmpty()) v else RoutineRules.Result.Invalid(planned)
            }
        }
    }

    /** Checks and saves. Returns the problems, or empty when it was saved. */
    suspend fun save(routine: Routine): List<RoutineRules.Problem> {
        val env = env()
        return when (val v = check(routine, env)) {
            is RoutineRules.Result.Invalid -> v.problems
            is RoutineRules.Result.Valid -> store.save(routine, env)
        }
    }
}
