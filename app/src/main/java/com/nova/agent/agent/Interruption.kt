package com.nova.agent.agent

import com.nova.agent.core.ContextText
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolOutcome

/**
 * What was going on when a request ended early: the user interrupted it, or it failed. Such a request
 * leaves no trace in Claude's history, so without this Claude wouldn't know that the message has gone
 * out already, and might send it again. The next request starts with a short note, and so does the one after
 * it, until one of them has gone through. Pure, unit-tested.
 */
class Interruption {
    private enum class Ending { NONE, STOPPED, FAILED, REPLY_CUT }

    private var ending = Ending.NONE
    private var request = ""
    private val done = mutableListOf<String>()
    private val unsure = mutableListOf<String>()
    private var running: String? = null
    private var acting = false
    private var notDone: String? = null

    /** A new request starts. What earlier ones did is kept until [settled]. */
    @Synchronized
    fun begin(words: String) {
        ending = Ending.NONE
        request = ContextText.clean(words, MAX_CHARS)
        running = null
        acting = false
        notDone = null
    }

    @Synchronized
    fun started(tool: String, input: Map<*, *>) {
        running = ContextText.clean("$tool ${input.values.joinToString(", ")}", MAX_CHARS)
        acting = false
    }

    /** Checks and questions are over: from here on the running tool changes something. */
    @Synchronized
    fun acting() { acting = true }

    /** Only what really happened, and never text from a screen or a website. */
    @Synchronized
    fun finished(tool: String, outcome: ToolOutcome) {
        val what = running ?: tool
        running = null
        acting = false
        if (outcome.status == OutcomeStatus.DONE && !outcome.isError && done.size < MAX_DONE) done += what
    }

    /** The user stopped the request while Claude or a tool was still working on it. */
    @Synchronized
    fun cutShort() {
        ending = Ending.STOPPED
        running?.let { if (!acting) notDone = it else if (unsure.size < MAX_DONE) unsure += it }
        running = null
    }

    /** The request ended without a proper answer. That only matters if something was done. */
    @Synchronized
    fun failed() { if (done.isNotEmpty() || unsure.isNotEmpty()) ending = Ending.FAILED }

    @Synchronized
    fun replyCutOff() { if (ending == Ending.NONE) ending = Ending.REPLY_CUT }

    /** Claude has answered, so its history has it all. */
    @Synchronized
    fun settled() {
        ending = Ending.NONE
        done.clear()
        unsure.clear()
    }

    /** What to put before the next request; empty when there is nothing to say. */
    @Synchronized
    fun note(): String = when (ending) {
        Ending.NONE -> ""
        Ending.REPLY_CUT -> "<interrupted>The user cut off your last reply while it was being spoken.</interrupted>\n"
        else -> buildString {
            append(if (ending == Ending.STOPPED) "<interrupted>The user stopped you while you were working on: \"" else "<interrupted>An error ended your work on: \"")
            append(request).append("\".")
            if (done.isNotEmpty()) append(" Already done: ").append(done.joinToString("; ")).append('.')
            if (unsure.isNotEmpty()) append(" Begun, may or may not have happened: ").append(unsure.joinToString("; ")).append('.')
            notDone?.let { append(" Not done: ").append(it).append('.') }
            append(" Don't do any of it again or go on with it unless they ask.</interrupted>\n")
        }
    }

    @Synchronized
    fun clear() {
        begin("")
        settled()
    }

    private companion object {
        const val MAX_CHARS = 200
        const val MAX_DONE = 8
    }
}
