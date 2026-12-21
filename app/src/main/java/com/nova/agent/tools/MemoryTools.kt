package com.nova.agent.tools

import com.nova.agent.context.ContactsSource
import com.nova.agent.context.Fact
import com.nova.agent.context.FactKind
import com.nova.agent.context.Facts
import com.nova.agent.context.MemoryContext
import com.nova.agent.context.MemoryRules
import com.nova.agent.context.MemoryStore
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.Preference
import com.nova.agent.core.ContextText
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** How facts are said back in confirmations and results. Pure, unit-tested. */
object MemoryText {
    fun describe(fact: Fact): String = when (fact.kind) {
        FactKind.PLACE, FactKind.PERSON -> "your ${Facts.withoutMy(fact.key)} is ${fact.value}"
        FactKind.PREFERENCE -> when (Preference.of(fact.key)) {
            Preference.MUSIC_APP -> "you like ${MusicApp.entries.firstOrNull { it.key == fact.value }?.label ?: fact.value} for music"
            Preference.NAV_MODE -> "you navigate by ${fact.value.replace('_', '-')}"
            Preference.REPLY_LANGUAGE -> "you want replies in ${fact.value}"
            Preference.QUIET_HOURS -> "your quiet hours are ${fact.value}"
            null -> "${fact.key} is ${fact.value}"
        }
    }

    /** One line per kind, for recall. Facts that fail the safety check are left out. */
    fun list(facts: List<Fact>, kind: FactKind?): String {
        val safe = facts.filter { (kind == null || it.kind == kind) && MemoryRules.isSafeText(it.key) && MemoryRules.isSafeText(it.value) }
        if (safe.isEmpty()) return "Nothing remembered${kind?.let { " (${it.label}s)" }.orEmpty()}."
        return FactKind.entries.filter { k -> safe.any { it.kind == k } }.joinToString("\n") { k ->
            val title = when (k) { FactKind.PLACE -> "Places"; FactKind.PERSON -> "People"; FactKind.PREFERENCE -> "Preferences" }
            "$title: " + safe.filter { it.kind == k }.take(MAX_LISTED).joinToString("; ") {
                "${ContextText.clean(it.key, MemoryContext.MAX_KEY)} = ${ContextText.clean(it.value, MemoryContext.MAX_VALUE)}"
            }
        }
    }

    private const val MAX_LISTED = 50
}

private fun kindOf(text: String?): FactKind? = FactKind.entries.firstOrNull { it.label == text }

private fun answer(text: String, error: Boolean = true) = ToolPlan.Answer(ToolOutcome(text, isError = error))

/**
 * Saves a fact the user told Nova (M6). Claude may propose one, but nothing is saved until the user
 * says yes: the tool is SENSITIVE, so ActionPolicy always asks, reading the fact back. The policy
 * also refuses it after untrusted text and needs the remembered name in the user's own words.
 */
class RememberTool(
    private val memory: MemoryStore,
    private val contacts: ContactsSource,
    private val now: () -> Long = System::currentTimeMillis,
) : NovaTool {
    override val name = "remember"
    override val tier = ActionTier.SENSITIVE

    override val definition = ToolSchema.tool(
        name,
        "Save a fact about the user on the phone after they told it to you or asked you to remember it: a place " +
            "(name -> address), a person (relationship or nickname -> exact contact name), or a preference. The " +
            "phone reads it back and saves it only if the user says yes, so don't ask first yourself. Never for " +
            "phone numbers, PINs, passwords or codes.",
        ToolSchema.enum("kind", "place, person or preference.", FactKind.entries.map { it.label }),
        ToolSchema.string(
            "name",
            "The place name ('gym', 'home') or the relationship or nickname exactly as the user said it ('my boss', " +
                "'mom'), or for a preference one of: music_app, nav_mode, reply_language, quiet_hours.",
        ),
        ToolSchema.string(
            "value",
            "The address; the contact's exact name as listed; or the preference: a music app (youtube_music, spotify, " +
                "jiosaavn, gaana, amazon_music), a travel mode (driving, two_wheeler, walking, bicycling), a language " +
                "name, or quiet hours as HH:MM-HH:MM in 24-hour time.",
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val kind = kindOf(input.string("kind")) ?: return answer("kind must be place, person or preference")
        val key = input.string("name") ?: return answer("name is empty")
        val value = input.string("value") ?: return answer("value is empty")
        val names = if (kind == FactKind.PERSON) contacts.names(limit = Int.MAX_VALUE) else emptyList()
        val fact = when (val verdict = MemoryRules.check(kind, key, value, names, now())) {
            is MemoryRules.Verdict.Refuse -> return answer("Not saved: ${verdict.why}. Tell the user: \"${verdict.toUser}\"")
            is MemoryRules.Verdict.Ok -> verdict.fact
        }
        val request = ActionRequest(
            toolName = name,
            declaredTier = tier,
            summary = "remember that ${MemoryText.describe(fact)}",
            savesMemory = true,
            // A preference's key is fixed ("music_app"); a place or person name must be the user's.
            requiredUserWords = if (kind == FactKind.PREFERENCE) null else Facts.withoutMy(fact.key),
        )
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            memory.put(fact)
            ToolOutcome("Saved: ${MemoryText.describe(fact)}. The user already said yes, so it is stored now; confirm in a few words.")
        }
    }
}

/** Deletes one remembered fact, after a yes. "Forget everything" is only in Settings. */
class ForgetTool(private val memory: MemoryStore) : NovaTool {
    override val name = "forget"
    override val tier = ActionTier.SENSITIVE

    override val definition = ToolSchema.tool(
        name,
        "Forget one remembered place, person or preference when the user asks. The phone asks the user first.",
        ToolSchema.enum("kind", "place, person or preference.", FactKind.entries.map { it.label }),
        ToolSchema.string("name", "The remembered name as listed ('gym', 'my boss') or the preference key (music_app, nav_mode, reply_language, quiet_hours)."),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val kind = kindOf(input.string("kind")) ?: return answer("kind must be place, person or preference")
        val key = input.string("name") ?: return answer("name is empty")
        memory.awaitLoaded()
        val facts = memory.facts().filter { it.kind == kind }
        val wanted = if (kind == FactKind.PREFERENCE) Preference.of(key)?.key ?: key else key
        val fact = Facts.find(facts, kind, wanted) ?: when (val m = NameMatcher.match(wanted, facts, { it.key })) {
            is NameMatch.Unique -> m.match.item
            is NameMatch.Unsure -> return answer(
                "Not sure which: ${m.candidates.joinToString(", ") { it.name }}. Ask the user which one, then call forget with that name.",
                error = false,
            )
            is NameMatch.NotFound -> return answer("Nothing remembered under '$key' (${kind.label}). Tell the user.", error = false)
        }
        val request = ActionRequest(name, tier, "forget that ${MemoryText.describe(fact)}", savesMemory = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            memory.remove(fact)
            ToolOutcome("Deleted: ${MemoryText.describe(fact)}. The user already said yes; confirm in a few words.")
        }
    }
}

/** Lists remembered facts. Personal content: a doubtful voice can't, and Phone-mode voice asks first. */
class RecallTool(private val memory: MemoryStore) : NovaTool {
    override val name = "recall"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "List what the user asked Nova to remember, when they ask what you remember or you need a fact the context " +
            "doesn't show (memory_not_shown). Not needed to act on remembered places and people: the tools resolve them.",
        ToolSchema.enum("kind", "Which facts: all, place, person or preference.", listOf("all") + FactKind.entries.map { it.label }),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val kind = kindOf(input.string("kind"))
        val request = ActionRequest(name, tier, "read out what I remember", readsPersonalContent = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            memory.awaitLoaded()
            ToolOutcome(MemoryText.list(memory.facts(), kind))
        }
    }
}
