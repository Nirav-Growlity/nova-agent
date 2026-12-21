package com.nova.agent.tools

import android.content.Intent
import android.net.Uri
import com.nova.agent.apps.InstalledApps
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.exec.DialTarget
import com.nova.agent.exec.Telephony
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/**
 * Opens a WhatsApp chat with the message typed in; the user taps Send. Nova never presses Send
 * in WhatsApp itself. Still SENSITIVE, since it opens a chat with someone's message on screen.
 */
class SendWhatsAppTool(
    private val resolver: ContactResolver,
    private val telephony: Telephony,
    private val apps: InstalledApps,
    private val launcher: ActivityLauncher,
) : NovaTool {
    override val name = "send_whatsapp"
    override val tier = ActionTier.SENSITIVE

    override val definition = ToolSchema.tool(
        name,
        "Open WhatsApp on a chat with one of the user's contacts, with the message already typed. " +
            "The user taps Send in WhatsApp themselves; tell them that.",
        ToolSchema.string("contact", "Contact name as the user said it, or the exact name from the contact list."),
        ToolSchema.string(
            "message",
            "The message exactly as the user dictated it, with only punctuation and capitalisation fixed. " +
                "Never add, drop or reword anything."
        ),
        ToolSchema.string(
            "which_number",
            "Number label if the user named one or answered which (mobile 2, work), otherwise an empty string.",
        ),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val query = input.string("contact") ?: return error("contact is empty; ask the user who to message")
        val message = input.string("message") ?: return error("message is empty; ask the user what to say")
        val pkg = WHATSAPP_PACKAGES.firstOrNull(apps::isInstalled)
            ?: return error("WhatsApp isn't installed on this phone.")
        // WhatsApp numbers are mobiles: prefer one when the contact has several and none was named.
        val found = when (val r = resolver.resolve(query, input.string("which_number") ?: "mobile")) {
            is ContactResolver.Result.Reply -> return ToolPlan.Answer(r.outcome)
            is ContactResolver.Result.Found -> r
        }
        val who = found.contact.name
        val digits = (telephony.classify(found.phone.number) as? DialTarget.Normal)
            ?.let { telephony.e164Digits(it.number) }
            ?: return error("$who's saved number can't be used for WhatsApp. Tell the user.")
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(message)}"),
        ).setPackage(pkg)
        val request = ActionRequest(
            toolName = name,
            declaredTier = tier,
            summary = "open WhatsApp to $who with \"$message\" ready to send",
            targetPackage = pkg,
            targetAppLabel = "WhatsApp",
        )
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            val result = launcher.launch(intent, "WhatsApp")
            ToolOutcome(
                result.describeFor("WhatsApp chat with $who") +
                    if (result.started) " The message is typed in; the user must tap Send." else "",
                isError = !result.started && !result.needsUserTap,
            )
        }
    }

    private fun error(text: String) = ToolPlan.Answer(ToolOutcome(text, isError = true))

    private companion object {
        val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")
    }
}
