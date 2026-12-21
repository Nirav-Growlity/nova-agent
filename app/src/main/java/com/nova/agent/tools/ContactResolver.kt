package com.nova.agent.tools

import com.nova.agent.context.Contact
import com.nova.agent.context.ContactsSource
import com.nova.agent.context.CorrectionKind
import com.nova.agent.context.CorrectionStore
import com.nova.agent.context.MemoryStore
import com.nova.agent.context.NameMatch
import com.nova.agent.context.NameMatcher
import com.nova.agent.context.PhoneChoice
import com.nova.agent.context.PhoneNumber

/**
 * Turns the name Claude heard into one contact and one number, or into a reply telling Claude
 * what to ask. Shared by call, SMS and WhatsApp. Replies name contacts and number labels only:
 * phone numbers never go to Claude.
 */
class ContactResolver(
    private val contacts: ContactsSource,
    private val corrections: CorrectionStore,
    private val memory: MemoryStore,
) {
    sealed class Result {
        data class Found(
            val contact: Contact,
            val phone: PhoneNumber,
            /** "Shruti Rao (mobile)", or just the name when it has one number. */
            val spoken: String,
        ) : Result()

        data class Reply(val outcome: ToolOutcome) : Result()
    }

    suspend fun resolve(query: String, whichNumber: String?): Result {
        if (!contacts.hasPermission()) {
            return reply("Nova can't read contacts: the Contacts permission is off. Tell the user to allow it in Nova's setup.")
        }
        val all = contacts.contacts()
        return when (val match = NameMatcher.match(query, all, { it.name }, aliases())) {
            is NameMatch.NotFound -> reply(
                "No contact matches '$query'. Ask the user to say the name again, or ask who they meant."
            )
            is NameMatch.Unsure if match.candidates.map { it.name }.distinct().size == 1 -> reply(
                "Several contacts are all named '${match.candidates.first().name}', so Nova can't tell them apart. " +
                    "Tell the user to rename one of them in Contacts."
            )
            is NameMatch.Unsure -> reply(
                "Not sure which contact '$query' means. Closest: ${match.candidates.joinToString(", ") { it.name }}. " +
                    "Ask the user which one (ask_user), then call this tool again with the exact contact name. " +
                    "If they correct a mishearing, also call remember_correction."
            )
            is NameMatch.Unique -> pickNumber(match.match.item, whichNumber)
        }
    }

    /** Learned mishearings plus remembered people ("my boss" -> Rahul Verma); a remembered person wins. */
    private suspend fun aliases(): Map<String, String> {
        memory.awaitLoaded()
        return corrections.aliases(CorrectionKind.CONTACT) + memory.contactAliases()
    }

    private fun pickNumber(contact: Contact, whichNumber: String?): Result =
        when (val choice = PhoneChoice.choose(contact.phones, whichNumber)) {
            is PhoneChoice.Result.Chosen -> Result.Found(contact, choice.phone, spoken(contact, choice.phone))
            is PhoneChoice.Result.Several -> reply(
                "${contact.name} has several numbers: ${choice.labels.joinToString(", ")}. Ask the user which one, " +
                    "then call this tool again with which_number set to that label."
            )
            PhoneChoice.Result.NoNumber -> reply("${contact.name} has no phone number saved.")
        }

    private fun spoken(contact: Contact, phone: PhoneNumber): String {
        val distinct = contact.phones.distinctBy { PhoneChoice.key(it.number) }
        if (distinct.size < 2) return contact.name
        val label = PhoneChoice.numberedLabels(distinct)[distinct.indexOfFirst { PhoneChoice.key(it.number) == PhoneChoice.key(phone.number) }]
        return "${contact.name} (${label.lowercase()})"
    }

    private fun reply(text: String) = Result.Reply(ToolOutcome(text, isError = true))
}
