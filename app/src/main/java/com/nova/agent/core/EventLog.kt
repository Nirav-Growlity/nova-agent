package com.nova.agent.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** One entry on the Debug screen. Never put secrets in here. */
sealed class NovaEvent {
    val timestamp: Long = System.currentTimeMillis()

    data class Transcript(val hypotheses: List<String>, val confidences: List<Float>, val engine: String) : NovaEvent()
    data class Channel(val channel: InputChannel, val audioMode: String, val locked: Boolean) : NovaEvent()
    data class AudioRoute(val mic: String, val output: String, val note: String = "") : NovaEvent()
    data class ToolCall(val name: String, val input: String) : NovaEvent()
    data class ToolResult(val name: String, val result: String, val isError: Boolean) : NovaEvent()
    data class Policy(val action: String, val decision: String, val reason: String) : NovaEvent()
    data class Stage(val stage: String, val millis: Long) : NovaEvent()
    data class Claude(val stopReason: String, val inputTokens: Long, val outputTokens: Long, val cacheRead: Long, val cacheWrite: Long) : NovaEvent()
    data class Launch(val target: String, val path: String, val detail: String) : NovaEvent()
    /** One voice check. Scores only; never audio or voiceprint data. */
    data class Speaker(
        val segment: String,
        val mic: String,
        val score: Float?,
        val confidence: Float,
        val decision: String,
        val detail: String,
    ) : NovaEvent()
    /** One whisper-detector verdict, with the measurements behind it (for tuning). */
    data class Whisper(val source: String, val isWhisper: Boolean, val detail: String) : NovaEvent()
    data class Info(val message: String) : NovaEvent()
    data class Error(val message: String) : NovaEvent()
}

/** In-memory ring buffer feeding the Debug screen. */
class EventLog(private val capacity: Int = 400) {
    private val _events = MutableStateFlow<List<NovaEvent>>(emptyList())
    val events: StateFlow<List<NovaEvent>> = _events

    fun add(event: NovaEvent) {
        _events.update { (it + event).takeLast(capacity) }
    }

    fun info(message: String) = add(NovaEvent.Info(message))
    fun error(message: String) = add(NovaEvent.Error(message))
    fun clear() { _events.value = emptyList() }
}

/** Measures one pipeline stage and logs it. */
inline fun <T> EventLog.timed(stage: String, block: () -> T): T {
    val start = System.nanoTime()
    try {
        return block()
    } finally {
        add(NovaEvent.Stage(stage, (System.nanoTime() - start) / 1_000_000))
    }
}
