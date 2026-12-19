package com.nova.agent.tools

import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.exec.DialTarget
import com.nova.agent.exec.Telephony
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Phone call to a contact through the default calling SIM. SENSITIVE: confirmed, then a cancel window. */
class CallContactTool(
    private val resolver: ContactResolver,
    private val telephony: Telephony,
    private val launcher: ActivityLauncher,
) : NovaTool {
    override val name = "call_contact"
    override val tier = ActionTier.SENSITIVE

    override val definition = ToolSchema.tool(
        name,
        "Phone call to one of the user's contacts. The phone matches the name (fuzzy, plus learned " +
            "corrections) and asks the user to confirm before dialling. If the result says it isn't " +
            "sure who, ask the user and call again with the exact contact name.",
        ToolSchema.string("contact", "Contact name as the user said it, or the exact name from the contact list."),
        ToolSchema.string(
            "which_number",
            "Number label if the user named one (mobile, home, work), otherwise an empty string."
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val query = input.string("contact")
            ?: return ToolPlan.Answer(ToolOutcome("contact is empty; ask the user who to call", isError = true))
        if (!telephony.canCall()) {
            return error("Nova isn't allowed to make calls. Tell the user to allow Phone calls in Nova's setup.")
        }
        val found = when (val r = resolver.resolve(query, input.string("which_number"))) {
            is ContactResolver.Result.Reply -> return ToolPlan.Answer(r.outcome)
            is ContactResolver.Result.Found -> r
        }
        val who = found.spoken
        return when (val target = telephony.classify(found.phone.number)) {
            is DialTarget.Emergency -> ToolPlan.Action(
                ActionRequest(name, tier, "open the dialer with $who's number (an emergency number) for you to tap call"),
                cancelWindowAnnouncement = null,
            ) {
                ToolOutcome(launcher.launch(telephony.dialIntent(target.number), "Phone").describeFor("Dialer for $who"))
            }
            DialTarget.Code, DialTarget.Invalid -> error(
                "$who's saved number is a service code or not a phone number, so Nova won't dial it. Tell the user."
            )
            is DialTarget.Normal -> {
                if (!telephony.hasDefaultCallSim()) {
                    return error(
                        "The phone asks which SIM to use for every call, so Nova can't call hands-free. Tell the user " +
                            "to pick a default SIM for calls in Android Settings > SIMs."
                    )
                }
                ToolPlan.Action(ActionRequest(name, tier, "call $who"), cancelWindowAnnouncement = "Calling $who.") {
                    if (telephony.placeCall(target.number)) ToolOutcome("Calling $who.")
                    else ToolOutcome("The call to $who wasn't placed: Nova lost the Phone calls permission. Tell the user.", isError = true)
                }
            }
        }
    }

    private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))
}
