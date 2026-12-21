package com.nova.agent.routines

import com.nova.agent.apps.AppMatchResult
import com.nova.agent.apps.AppMatcher
import com.nova.agent.apps.LaunchableApp
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.MemoryRules
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.PhoneChoice
import com.nova.agent.context.PhoneNumber
import com.nova.agent.core.ContextText
import com.nova.agent.core.Fuzzy
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.PaymentDenylist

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
        }
        if (routine.steps.isEmpty()) problems += Problem(null, "Add at least one step.")
        if (routine.steps.size > MAX_STEPS) problems += Problem(null, "A routine can have at most $MAX_STEPS steps.")
        if (routine.steps.count { it.tool == "use_app" } > MAX_APP_STEPS) {
            problems += Problem(null, "A routine can use apps at most $MAX_APP_STEPS times.")
        }
        val steps = routine.steps.mapIndexed { i, step -> checkStep(step, env) { problems += Problem(i, it) } }
        return if (problems.isEmpty()) Result.Valid(Routine(routine.id, name, steps)) else Result.Invalid(problems)
    }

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
    const val PAYMENT = "That's a payment step; routines can't pay."
}
