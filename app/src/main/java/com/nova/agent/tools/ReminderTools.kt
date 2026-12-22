package com.nova.agent.tools

import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.reminders.Reminder
import com.nova.agent.reminders.Reminders
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/** What the reminder tools need from the app (faked in tests). */
interface ReminderDesk {
    suspend fun all(): List<Reminder>
    /** False when the list is full. */
    suspend fun add(reminder: Reminder): Boolean
    suspend fun remove(id: String)
    /** Sets the alarm for the next one; false when that failed. */
    suspend fun arm(): Boolean
    /** Nova's reminder notifications would be seen. */
    val visible: Boolean
    /** Android lets Nova be on time; otherwise up to an hour late. */
    val exact: Boolean
    fun now(): LocalDateTime
}

/**
 * "Remind me to call Mom at 6." SAFE like an alarm, except that once web, message or app text is in
 * the session the user is asked first, so such text can't plant a reminder.
 */
class SetReminderTool(private val desk: ReminderDesk) : NovaTool {
    override val name = "set_reminder"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Remind the user of something once, with a notification at a date and time. Work out both from what the user said " +
            "and local_time. If they gave no time, ask for it first. For something that should ring, use set_alarm.",
        ToolSchema.string("text", "What to remind about, short, in the user's words: 'call Mom', 'take the medicine'."),
        ToolSchema.string("date", "Date as YYYY-MM-DD."),
        ToolSchema.integer("hour", "Hour, 0-23 (24-hour clock)."),
        ToolSchema.integer("minute", "Minute, 0-59."),
        strict = false,
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val text = input.string("text")?.replace(Regex("\\s+"), " ")?.take(Reminders.MAX_TEXT) ?: return no("text is empty")
        val date = input.string("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return no("date must be YYYY-MM-DD")
        val hour = input.int("hour")?.takeIf { it in 0..23 } ?: return no("hour must be 0-23")
        val minute = input.int("minute")?.takeIf { it in 0..59 } ?: return no("minute must be 0-59")
        val at = LocalDateTime.of(date, LocalTime.of(hour, minute))
        val now = desk.now()
        if (!at.isAfter(now)) return no("${Reminders.whenText(at, now.toLocalDate())} has already passed. Use a later time, or ask the user which day they mean")
        if (at.isAfter(now.plusYears(MAX_YEARS))) return no("that is more than $MAX_YEARS years away; check the date with the user")

        val whenText = Reminders.whenText(at, now.toLocalDate())
        val request = ActionRequest(name, tier, "remind you $whenText: $text", confirmIfUntrusted = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            if (!desk.add(Reminder(UUID.randomUUID().toString(), text, at))) {
                val full = "You already have ${Reminders.MAX} reminders. Cancel some first."
                return@Action ToolOutcome("Not saved. Tell the user: \"$full\"", isError = true, userSummary = full)
            }
            val armed = desk.arm()
            val problem = when {
                !armed -> "It is saved, but the phone's alarm couldn't be set, so it may come late."
                !desk.visible -> "It is saved, but Nova's notifications are off, so it won't be seen. Turn them on in Nova's Setup tab."
                !desk.exact -> "It may come up to an hour late until \"Alarms & reminders\" is allowed in Nova's Setup tab."
                else -> null
            }
            ToolOutcome(
                "Reminder set for $whenText: $text." + (problem?.let { " Tell the user this too: $it" } ?: " Confirm in a few words, with the time."),
                userSummary = "Reminder set for $whenText.",
            )
        }
    }

    private companion object { const val MAX_YEARS = 2L }
}

/** Reads out the reminders to come. Personal content, like `recall`. */
class ListRemindersTool(private val desk: ReminderDesk) : NovaTool {
    override val name = "list_reminders"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(name, "List the reminders that are still to come, soonest first.", strict = false)

    override suspend fun plan(input: ToolInput): ToolPlan =
        ToolPlan.Action(ActionRequest(name, tier, "read out your reminders", readsPersonalContent = true), cancelWindowAnnouncement = null) {
            Reminders.list(desk.all(), desk.now().toLocalDate()).let { ToolOutcome(it, userSummary = it) }
        }
}

/**
 * Cancels one reminder. Finding it happens after the policy check, not in [plan]: "which one, X or
 * Y?" reads reminders out, so it needs the same voice check as listing them.
 */
class CancelReminderTool(private val desk: ReminderDesk) : NovaTool {
    override val name = "cancel_reminder"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Cancel one reminder the user no longer wants.",
        ToolSchema.string("words", "Words from the reminder, its time, or both: 'milk', 'medicine 9 PM'."),
        strict = false,
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val words = input.string("words")?.take(Reminders.MAX_TEXT) ?: return no("words is empty")
        val request = ActionRequest(name, tier, "cancel the reminder \"$words\"", readsPersonalContent = true, confirmIfUntrusted = true)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            val all = desk.all()
            val today = desk.now().toLocalDate()
            val found = Reminders.find(all, words, today)
            when (found.size) {
                0 -> ToolOutcome("No reminder matches \"$words\". Nothing was cancelled. The reminders are:\n${Reminders.list(all, today)}", status = OutcomeStatus.NOT_RUN)
                1 -> {
                    desk.remove(found[0].id)
                    desk.arm()
                    ToolOutcome("Cancelled: ${Reminders.line(found[0], today)}. Confirm in a few words.", userSummary = "Reminder cancelled.")
                }
                else -> ToolOutcome(
                    "More than one matches; nothing was cancelled. Ask the user which one, then call this again with its words and time:\n" +
                        Reminders.list(found, today),
                    status = OutcomeStatus.NOT_RUN,
                )
            }
        }
    }
}

private fun no(why: String) = ToolPlan.Answer(ToolOutcome("$why.", isError = true))
