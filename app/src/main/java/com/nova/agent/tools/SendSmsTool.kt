package com.nova.agent.tools

import com.nova.agent.exec.DialTarget
import com.nova.agent.exec.Telephony
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Text message to a contact through the default SMS SIM. SENSITIVE: confirmed, then a cancel window. */
class SendSmsTool(
    private val resolver: ContactResolver,
    private val telephony: Telephony,
) : NovaTool {
    override val name = "send_sms"
    override val tier = ActionTier.SENSITIVE

    override val definition = ToolSchema.tool(
        name,
        "Send an SMS text message to one of the user's contacts. The phone reads the message back " +
            "and asks the user to confirm before sending. Use the user's own words for the message.",
        ToolSchema.string("contact", "Contact name as the user said it, or the exact name from the contact list."),
        ToolSchema.string(
            "message",
            "The message exactly as the user dictated it, with only punctuation and capitalisation fixed. " +
                "Never add, drop or reword anything."
        ),
        ToolSchema.string(
            "which_number",
            "Number label if the user named one (mobile, home, work), otherwise an empty string."
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val query = input.string("contact")
            ?: return error("contact is empty; ask the user who to text")
        val message = input.string("message")
            ?: return error("message is empty; ask the user what to say")
        if (message.length > MAX_LENGTH) return error("That message is too long for a text ($MAX_LENGTH characters max).")
        if (!telephony.canSms()) {
            return error("Nova isn't allowed to send texts. Tell the user to allow SMS in Nova's setup.")
        }
        val found = when (val r = resolver.resolve(query, input.string("which_number"))) {
            is ContactResolver.Result.Reply -> return ToolPlan.Answer(r.outcome)
            is ContactResolver.Result.Found -> r
        }
        val who = found.spoken
        val target = telephony.classify(found.phone.number) as? DialTarget.Normal
            ?: return error("$who's saved number isn't a regular phone number, so Nova won't text it. Tell the user.")
        if (!telephony.hasDefaultSmsSim()) {
            return error(
                "The phone asks which SIM to use for every text, so Nova can't send hands-free. Tell the user " +
                    "to pick a default SIM for SMS in Android Settings > SIMs."
            )
        }
        val request = ActionRequest(name, tier, "text $who: \"$message\"")
        return ToolPlan.Action(request, cancelWindowAnnouncement = "Sending to $who.") {
            when (val result = telephony.sendSms(target.number, message)) {
                Telephony.SmsResult.Sent -> ToolOutcome("Text sent to $who.")
                Telephony.SmsResult.Unknown -> ToolOutcome("Text to $who handed to the phone; no sent report yet, it may be delayed.")
                is Telephony.SmsResult.Failed -> ToolOutcome("Text to $who failed (radio error ${result.code}). Tell the user it wasn't sent.", isError = true)
            }
        }
    }

    private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))

    private companion object { const val MAX_LENGTH = 1000 }
}
