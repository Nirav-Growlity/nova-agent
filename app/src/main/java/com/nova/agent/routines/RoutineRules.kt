package com.nova.agent.routines

import com.nova.agent.apps.AppMatchResult
import com.nova.agent.apps.AppMatcher
import com.nova.agent.apps.LaunchableApp
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.Facts
import com.nova.agent.context.MemoryRules
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.PhoneChoice
import com.nova.agent.context.PhoneNumber
import com.nova.agent.core.ContextText
import com.nova.agent.core.Fuzzy
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.PaymentDenylist
import java.time.ZonedDateTime

/**
 * What the phone knows when a routine is saved. Null lists skip that check (on load, before the app
 * and contact lists exist); the tools resolve names again at run time anyway.
 */
data class RoutineEnv(
    val apps: List<LaunchableApp>?,
    /** One entry per contact, not de-duplicated: two people with the same name appear twice. */
    val contactNames: List<String>?,
    /** Each contact's numbers, to check a text or call step can pick one without asking. */
    val phones: Map<String, List<PhoneNumber>>? = null,
    /**
     * Set when the user saves (Settings or create_routine): then a once trigger must be ahead of
     * this time and new names can't be command words. Null on load, where nothing is refused for
     * having become stale (a once trigger that fired, a pin removed): the routine is kept.
     */
    val savingAt: ZonedDateTime? = null,
    /** Remembered place names (memory), for arrival and leaving triggers. */
    val places: List<String>? = null,
    /** Places whose location is set (Facts.matchKey of the name). */
    val pinnedPlaces: Set<String>? = null,
) {
    companion object {
        val STRUCTURE_ONLY = RoutineEnv(null, null)
    }
}

/**
 * Validates and normalises a routine before it is saved (and again when loaded). This is defence
 * in depth: whatever is stored, every step still goes through ActionPolicy when it runs. Pure,
 * unit-tested.
 */
object RoutineRules {
    const val MAX_STEPS = 10
    const val MAX_APP_STEPS = 3
    const val MAX_NAME = 40
    const val MAX_ROUTINES = 30

    data class Problem(
        /** 0-based step, or null for the routine as a whole. */
        val step: Int?,
        val message: String,
        /** About the trigger (shown in the editor's trigger section). */
        val trigger: Boolean = false,
    )

    sealed class Result {
        data class Valid(val routine: Routine) : Result()
        data class Invalid(val problems: List<Problem>) : Result()
    }

    fun validate(routine: Routine, others: List<Routine>, env: RoutineEnv): Result {
        val problems = mutableListOf<Problem>()
        val name = ContextText.clean(routine.name, MAX_NAME + 1)
        when {
            name.none { it.isLetter() } -> problems += Problem(null, "Give the routine a name.")
            // run_routine only runs a routine whose name the user said; the policy ignores names under 3 letters.
            Fuzzy.compact(name).length < ActionPolicy.MIN_LEARNED_LENGTH || name.length > MAX_NAME ->
                problems += Problem(null, "Use a name of ${ActionPolicy.MIN_LEARNED_LENGTH} to $MAX_NAME characters.")
            !MemoryRules.isSafeText(name) -> problems += Problem(null, NO_SECRETS)
            others.any { it.id != routine.id && Fuzzy.compact(it.name) == Fuzzy.compact(name) } ->
                problems += Problem(null, "You already have a routine called \"$name\".")
            // run_routine runs a routine whose name is in the request; a name made only of command
            // words ("music", "play music") would match ordinary requests. Checked on save only, so an
            // old routine with such a name still loads.
            env.savingAt != null && isCommandName(name) -> problems += Problem(null, COMMAND_NAME)
        }
        if (routine.steps.isEmpty()) problems += Problem(null, "Add at least one step.")
        if (routine.steps.size > MAX_STEPS) problems += Problem(null, "A routine can have at most $MAX_STEPS steps.")
        if (routine.steps.count { it.tool == "use_app" } > MAX_APP_STEPS) {
            problems += Problem(null, "A routine can use apps at most $MAX_APP_STEPS times.")
        }
        val steps = routine.steps.mapIndexed { i, step -> checkStep(step, env) { problems += Problem(i, it) } }
        val trigger = routine.trigger?.let { t ->
            val found = mutableListOf<String>()
            val checked = checkTrigger(t, steps, env) { found += it }
            when {
                found.isEmpty() -> checked
                // Saving: tell the user. Loading: drop the trigger (or just the opt-in), keep the routine.
                env.savingAt != null -> { problems += found.map { Problem(null, it, trigger = true) }; checked }
                found == listOf(NOT_SIMPLE) -> checked.copy(runSafeSteps = false)
                else -> null
            }
        }
        return if (problems.isEmpty()) Result.Valid(Routine(routine.id, name, steps, trigger)) else Result.Invalid(problems)
    }

    /** Problems with a trigger; returns it normalised (a place by its remembered name). */
    private fun checkTrigger(t: RoutineTrigger, steps: List<RoutineStep>, env: RoutineEnv, problem: (String) -> Unit): RoutineTrigger {
        var event = t.event
        when (val e = t.event) {
            is TriggerEvent.Weekly -> if (e.days.isEmpty()) problem(NO_DAYS)
            is TriggerEvent.Once -> env.savingAt?.let { now ->
                if (!ZonedDateTime.of(e.date, e.time, now.zone).isAfter(now)) problem(TIME_PASSED)
            }
            is TriggerEvent.Place -> {
                val name = ContextText.clean(e.place, MemoryRules.MAX_KEY)
                if (name.isEmpty()) problem("Choose a place.")
                else if (env.places != null) {
                    val known = env.places.firstOrNull { Facts.matchKey(it) == Facts.matchKey(name) }
                    when {
                        known == null -> problem("Nova doesn't know a place called $name. Ask Nova to remember it first (\"remember my $name is …\").")
                        env.pinnedPlaces != null && Facts.matchKey(known) !in env.pinnedPlaces ->
                            problem("Set where $known is first: tap Use where I am now while you're there.")
                        else -> event = e.copy(place = known)
                    }
                }
            }
        }
        // The opt-in covers only steps that open nothing and ask nothing (TriggerFire.SIMPLE_STEPS).
        if (t.runSafeSteps && !com.nova.agent.routines.triggers.TriggerFire.canRunAlone(steps)) problem(NOT_SIMPLE)
        return t.copy(event = event)
    }

    private fun isCommandName(name: String): Boolean {
        val words = Fuzzy.words(name).map(Fuzzy::compact).filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { it in COMMAND_WORDS }
    }

    private val COMMAND_WORDS = setOf(
        "call", "text", "message", "sms", "whatsapp", "play", "music", "pause", "resume", "next", "previous", "open",
        "stop", "cancel", "yes", "no", "nova", "alarm", "timer", "set", "navigate", "run", "routine", "my", "the",
    )

    private fun checkStep(step: RoutineStep, env: RoutineEnv, problem: (String) -> Unit): RoutineStep {
        val spec = RoutineSteps.spec(step.tool) ?: run {
            problem("That kind of step can't be in a routine.")
            return step
        }
        val args = LinkedHashMap<String, String>()
        for (field in spec.fields) {
            val raw = step.args[field.key]?.trim().orEmpty()
            if (raw.isEmpty()) {
                if (field.required) problem("${field.label} is missing.") else args[field.key] = field.default
                continue
            }
            if (!MemoryRules.isSafeText(raw)) { problem(NO_SECRETS); continue }
            if (raw.length > field.maxLength) { problem("${field.label} is longer than ${field.maxLength} characters."); continue }
            args[field.key] = when (field.kind) {
                StepField.Kind.TEXT -> ContextText.clean(raw, field.maxLength)
                StepField.Kind.LONG_TEXT -> raw
                StepField.Kind.NUMBER -> raw.toIntOrNull()?.takeIf { it in field.min..field.max }?.toString()
                    ?: run { problem("${field.label} must be ${field.min} to ${field.max}."); continue }
                StepField.Kind.CHOICE -> raw.lowercase().takeIf { it in field.choices }
                    ?: run { problem("${field.label} must be one of ${field.choices.joinToString(", ")}."); continue }
                StepField.Kind.APP -> app(raw, env.apps) ?: run { problem(appProblem(raw, env.apps)); continue }
                StepField.Kind.CONTACT -> contact(raw, env.contactNames) ?: run { problem(contactProblem(raw, env.contactNames)); continue }
            }
        }
        if (step.tool == "use_app" && PaymentDenylist.isPaymentUiText(args["task"])) problem(PAYMENT)
        // A step can't stop to ask which number, so a contact with several must say which one now.
        // WhatsApp picks a mobile number when nothing is said, as send_whatsapp does.
        val contact = args["contact"]
        if (contact != null && spec.fields.any { it.key == "which_number" }) {
            val which = args["which_number"]?.takeIf(String::isNotBlank) ?: if (step.tool == "send_whatsapp") "mobile" else null
            val choice = env.phones?.get(contact)?.let { PhoneChoice.choose(it, which) }
            when (choice) {
                is PhoneChoice.Result.Several ->
                    problem("$contact has more than one number (${choice.labels.joinToString(", ")}). Fill in which one.")
                PhoneChoice.Result.NoNumber -> problem("$contact has no phone number.")
                else -> Unit
            }
        }
        return RoutineStep(step.tool, args)
    }

    /** The app's exact label, or null when it is a payment/guarded app or doesn't resolve to one app. */
    private fun app(query: String, apps: List<LaunchableApp>?): String? {
        if (PaymentDenylist.isPaymentAppLabel(query)) return null
        if (apps == null) return query
        val match = (AppMatcher.match(query, apps) as? AppMatchResult.Unique)?.match?.app ?: return null
        if (PaymentDenylist.isPaymentPackage(match.packageName) || PaymentDenylist.isPaymentAppLabel(match.label) ||
            PaymentDenylist.isGuardedSystemPackage(match.packageName)
        ) return null
        return match.label
    }

    private fun appProblem(query: String, apps: List<LaunchableApp>?): String {
        if (PaymentDenylist.isPaymentAppLabel(query)) return PAYMENT
        apps ?: return "Check the app name."
        return when (val m = AppMatcher.match(query, apps)) {
            is AppMatchResult.Unique -> if (PaymentDenylist.isGuardedSystemPackage(m.match.app.packageName)) {
                "Nova can't use ${m.match.app.label} in a routine."
            } else PAYMENT
            is AppMatchResult.Ambiguous -> "Several apps match \"$query\": ${m.candidates.joinToString(", ") { it.app.label }}. Use the exact name."
            is AppMatchResult.NotFound -> "No installed app matches \"$query\"."
        }
    }

    /**
     * The contact's exact name, or null unless exactly one contact matches clearly. [names] has one
     * entry per contact, so two people with the same name appear twice and are refused: a step
     * can't stop to ask which of them.
     */
    private fun contact(query: String, names: List<String>?): String? {
        if (names == null) return query
        val usable = names.filterNot(ContactsSource::looksLikeNumber)
        val name = (NameMatcher.match(query, usable, { it }) as? NameMatch.Unique)?.match?.name ?: return null
        return name.takeIf { n -> usable.count { it == n } == 1 }
    }

    private fun contactProblem(query: String, names: List<String>?): String {
        val usable = names.orEmpty().filterNot(ContactsSource::looksLikeNumber)
        return when (val m = NameMatcher.match(query, usable, { it })) {
            is NameMatch.Unique -> namesake(m.match.name)
            is NameMatch.Unsure if m.candidates.map { it.name }.distinct().size == 1 -> namesake(m.candidates.first().name)
            is NameMatch.Unsure -> "Not sure which contact: ${m.candidates.map { it.name }.distinct().joinToString(", ")}. Use the full name."
            else -> "No contact matches \"$query\"."
        }
    }

    private fun namesake(name: String) =
        "Two contacts are named $name, so Nova can't tell them apart. Rename one of them in Contacts."

    const val NO_SECRETS = "Phone numbers, PINs and passwords can't be in a routine."
    const val COMMAND_NAME = "Use a name that isn't just a command, like \"good morning\" rather than \"music\"."
    const val NO_DAYS = "Pick at least one day."
    const val TIME_PASSED = "That time has already passed today."
    const val NOT_SIMPLE = "Running without asking only works when every step is Say my next alarm or Pause, resume or skip."
    const val PAYMENT = "That's a payment step; routines can't pay."
}
