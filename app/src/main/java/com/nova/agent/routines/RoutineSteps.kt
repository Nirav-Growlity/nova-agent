package com.nova.agent.routines

import com.nova.agent.tools.MusicApp

/** One input of a step, mirroring the tool's own schema (and checked like the tool checks it). */
data class StepField(
    val key: String,
    val label: String,
    val kind: Kind,
    val required: Boolean = true,
    val min: Int = 0,
    val max: Int = 0,
    val choices: List<String> = emptyList(),
    /** Used when an optional field is left empty. */
    val default: String = "",
    val maxLength: Int = 80,
) {
    enum class Kind { TEXT, LONG_TEXT, NUMBER, CHOICE, APP, CONTACT }
}

/** A tool that may be a routine step, with the label the Routines screen shows. */
data class StepSpec(val tool: String, val label: String, val fields: List<StepField>)

/**
 * The routine step allowlist. Anything not here (asking the user, memory, learning names, running
 * another routine, screen actions) can never be a step, at save time or at run time.
 */
object RoutineSteps {
    val specs: List<StepSpec> = listOf(
        StepSpec("next_alarm", "Say my next alarm", emptyList()),
        StepSpec("play_music", "Play music", listOf(
            StepField("query", "What to play", StepField.Kind.TEXT),
            StepField("app", "Music app", StepField.Kind.CHOICE, required = false, choices = listOf("any") + MusicApp.entries.map { it.key }, default = "any"),
        )),
        StepSpec("media_control", "Pause, resume or skip", listOf(
            StepField("command", "Command", StepField.Kind.CHOICE, choices = listOf("play", "pause", "next", "previous")),
        )),
        StepSpec("start_navigation", "Navigate", listOf(
            StepField("destination", "Destination or saved place", StepField.Kind.TEXT, maxLength = 160),
            StepField("travel_mode", "Travel mode", StepField.Kind.CHOICE, required = false,
                choices = listOf("driving", "two_wheeler", "walking", "bicycling"), default = "driving"),
        )),
        StepSpec("open_app", "Open an app", listOf(StepField("app_name", "App", StepField.Kind.APP))),
        StepSpec("set_alarm", "Set an alarm", listOf(
            StepField("hour", "Hour (0-23)", StepField.Kind.NUMBER, min = 0, max = 23),
            StepField("minute", "Minute", StepField.Kind.NUMBER, min = 0, max = 59),
            StepField("label", "Label", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("set_timer", "Start a timer", listOf(
            StepField("seconds", "Seconds", StepField.Kind.NUMBER, min = 1, max = 24 * 60 * 60),
            StepField("label", "Label", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("read_notifications", "Read my notifications", listOf(
            StepField("app", "Only from this app", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("call_contact", "Call", listOf(
            StepField("contact", "Contact", StepField.Kind.CONTACT),
            StepField("which_number", "Which number (e.g. mobile)", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("send_sms", "Text (SMS)", listOf(
            StepField("contact", "Contact", StepField.Kind.CONTACT),
            StepField("message", "Message", StepField.Kind.LONG_TEXT, maxLength = 500),
            StepField("which_number", "Which number (e.g. mobile)", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("send_whatsapp", "WhatsApp message", listOf(
            StepField("contact", "Contact", StepField.Kind.CONTACT),
            StepField("message", "Message", StepField.Kind.LONG_TEXT, maxLength = 500),
            StepField("which_number", "Which number (e.g. mobile 2)", StepField.Kind.TEXT, required = false),
        )),
        StepSpec("use_app", "Do something in an app", listOf(
            StepField("app_name", "App", StepField.Kind.APP),
            StepField("task", "What to do", StepField.Kind.LONG_TEXT, maxLength = 300),
        )),
    )

    val allowed: Set<String> = specs.map { it.tool }.toSet()

    fun spec(tool: String): StepSpec? = specs.firstOrNull { it.tool == tool }

    /** "Play music: morning playlist", for lists and confirmations. */
    fun describe(step: RoutineStep): String {
        val spec = spec(step.tool) ?: return step.tool
        val main = spec.fields.filter { it.required }.mapNotNull { step.args[it.key]?.takeIf(String::isNotBlank) }
        return if (main.isEmpty()) spec.label else "${spec.label}: ${main.joinToString(", ")}"
    }
}
