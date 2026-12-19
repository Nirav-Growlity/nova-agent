package com.nova.agent.agent

/**
 * Claude sometimes answers in Markdown even when told not to. Replies are shown in plain text
 * views and spoken by TTS, so emphasis markers and heading hashes are removed. Pure, unit-tested.
 */
object PlainText {
    private val emphasis = Regex("(\\*\\*|__)(.+?)\\1")
    private val heading = Regex("(?m)^#{1,6}\\s+")
    private val bullet = Regex("(?m)^\\s*[*•]\\s+")

    fun of(text: String): String = text
        .replace(emphasis, "$2")
        .replace(heading, "")
        .replace(bullet, "- ")
        .trim()
}
