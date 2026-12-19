package com.nova.agent.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class ChatRole { USER, NOVA, TOOL, POLICY, SYSTEM }

data class ChatMessage(
    val role: ChatRole,
    val text: String,
    val channel: InputChannel? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

/** Conversation history shown on the chat screen and the floating input. */
class ConversationStore(private val capacity: Int = 200) {
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    fun add(message: ChatMessage) {
        _messages.update { (it + message).takeLast(capacity) }
    }

    fun lastNovaReply(): ChatMessage? = _messages.value.lastOrNull { it.role == ChatRole.NOVA }
    fun clear() { _messages.value = emptyList() }
}
