package com.nova.agent.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.nova.agent.security.Secret
import com.nova.agent.security.SecretStore
import java.time.Duration

/** One Anthropic client for the whole app, rebuilt when the saved key changes. */
class ClaudeClients(private val secrets: SecretStore) {
    private var client: AnthropicClient? = null
    private var clientKeyHash = 0

    suspend fun get(): AnthropicClient? {
        val key = secrets.get(Secret.CLAUDE_API_KEY) ?: return null
        synchronized(this) {
            if (client == null || key.hashCode() != clientKeyHash) {
                client?.close()
                client = AnthropicOkHttpClient.builder()
                    .apiKey(key)
                    .timeout(Duration.ofSeconds(20))
                    .maxRetries(1)
                    .build()
                clientKeyHash = key.hashCode()
            }
            return client
        }
    }

    companion object {
        fun errorMessage(e: Exception): String = when (e) {
            is UnauthorizedException, is PermissionDeniedException -> "My Claude API key was rejected. Check it in settings."
            is RateLimitException -> "Claude is rate limiting me. Try again in a moment."
            is OverloadedException -> "Claude is overloaded right now. Try again shortly."
            is AnthropicServiceException -> "Claude returned an error (${e.statusCode()})."
            is AnthropicIoException -> "I can't reach Claude. Check your internet connection."
            else -> "Something went wrong talking to Claude."
        }
    }
}
