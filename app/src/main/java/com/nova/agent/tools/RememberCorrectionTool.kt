package com.nova.agent.tools

import com.nova.agent.context.ContactsSource
import com.nova.agent.context.Correction
import com.nova.agent.context.CorrectionKind
import com.nova.agent.context.CorrectionStore
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.PlacesSource
import com.nova.agent.core.Fuzzy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/**
 * Learns a mishearing from the user's correction ("no, I said Shruti"), so next time "shooty"
 * goes straight to Shruti. Stored encrypted on the phone only.
 *
 * Guards: [meant] must be a real contact or saved place; [heard] can't be, or strongly match,
 * another real name (that would hijack it); and ActionPolicy only allows it when [heard] is in
 * the user's own words, said in their voice, with no notification text in the conversation.
 */
class RememberCorrectionTool(
    private val corrections: CorrectionStore,
    private val contacts: ContactsSource,
    private val places: PlacesSource,
) : NovaTool {
    override val name = "remember_correction"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Remember a name the speech recognizer got wrong, after the user corrected it (\"no, I said " +
            "Shruti\"). Only for contacts and saved places, and only from the user's own correction.",
        ToolSchema.enum("kind", "contact or place.", listOf("contact", "place")),
        ToolSchema.string("heard", "The wrong text exactly as it appeared in the user's earlier request, e.g. 'shooty'."),
        ToolSchema.string("meant", "The exact contact or saved place name the user meant, e.g. 'Shruti Rao'."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val kind = when (input.string("kind")) {
            "contact" -> CorrectionKind.CONTACT
            "place" -> CorrectionKind.PLACE
            else -> return error("kind must be contact or place")
        }
        val heard = input.string("heard") ?: return error("heard is empty")
        val meant = input.string("meant") ?: return error("meant is empty")
        val names = when (kind) {
            CorrectionKind.CONTACT -> contacts.names(limit = Int.MAX_VALUE)
            CorrectionKind.PLACE -> places.places().map { it.name }
        }
        val target = when (val verdict = CorrectionRules.check(heard, meant, names)) {
            is CorrectionRules.Verdict.Refuse -> return error(verdict.why)
            is CorrectionRules.Verdict.Ok -> verdict.name
        }
        val request = ActionRequest(name, tier, "remember that \"$heard\" means $target", learnsFrom = heard)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            corrections.add(Correction(kind, heard, target))
            ToolOutcome("Learned: \"$heard\" means $target.")
        }
    }

    private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))
}

/** Which corrections may be learned. Pure, unit-tested. */
object CorrectionRules {
    sealed class Verdict {
        /** [name] is the real contact/place name, spelled as stored. */
        data class Ok(val name: String) : Verdict()
        data class Refuse(val why: String) : Verdict()
    }

    fun check(heard: String, meant: String, names: List<String>): Verdict {
        val h = Fuzzy.compact(heard)
        val m = Fuzzy.compact(meant)
        if (h.isEmpty() || m.isEmpty()) return Verdict.Refuse("heard and meant can't be empty")
        if (h == m) return Verdict.Refuse("heard and meant are the same; nothing to learn")
        val target = names.firstOrNull { Fuzzy.compact(it) == m }
            ?: return Verdict.Refuse("'$meant' is not an exact contact or saved place name. Use the name exactly as listed.")
        // Another real name, or a strong match for one: "Mom" -> Rahul, or "Shruti" -> Ruchi, which
        // would beat Shruti Rao's own first-name match from then on.
        val rivals = when (val match = NameMatcher.match(heard, names, { it })) {
            is NameMatch.Unique -> listOf(match.match)
            is NameMatch.Unsure -> match.candidates
            is NameMatch.NotFound -> emptyList()
        }
        rivals.firstOrNull { it.score >= NameMatcher.STRONG && it.name != target }?.let {
            return Verdict.Refuse("'$heard' already matches ${it.name}, so learning it would take that name over. Tell the user.")
        }
        return Verdict.Ok(target)
    }
}
