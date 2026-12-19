package com.nova.agent.voice.speaker

import ai.picovoice.eagle.Eagle
import ai.picovoice.eagle.EagleException
import android.content.Context
import com.nova.agent.core.EventLog
import com.nova.agent.security.Secret
import com.nova.agent.security.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the one runtime Eagle instance.
 *
 *  - Eagle's native handle isn't thread-safe, and wake checks, command checks and the Settings
 *    test can overlap, so every call and every rebuild goes through one mutex.
 *  - Building Eagle activates the AccessKey online. Picovoice throttles repeated activations,
 *    so the instance lives as long as the key is unchanged, and failures back off (30 s, doubling
 *    to 10 min) instead of retrying on every wake word.
 *  - Profiles are passed on each call, so enrolling or deleting a voiceprint needs no rebuild.
 */
class EagleEngine(
    private val context: Context,
    private val secrets: SecretStore,
    private val log: EventLog,
) {
    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        data class Unavailable(val reason: String) : Result<Nothing>()
    }

    private val mutex = Mutex()
    private var eagle: Eagle? = null
    private var activeKey: String? = null
    private var retryAt = 0L
    private var backoffMs = INITIAL_BACKOFF_MS

    /** Runs [block] with a ready Eagle on a background thread, one caller at a time. */
    suspend fun <T> use(block: (Eagle) -> T): Result<T> = mutex.withLock {
        withContext(Dispatchers.Default) {
            val ready = when (val e = ensure()) {
                is Result.Ok -> e.value
                is Result.Unavailable -> return@withContext e
            }
            try {
                Result.Ok(block(ready))
            } catch (e: Exception) {
                // EagleException, or anything thrown by native profile parsing: degrade to "unverified".
                log.error("Eagle: ${e.javaClass.simpleName}: ${redact(e.message, activeKey.orEmpty())}")
                Result.Unavailable(e.javaClass.simpleName)
            }
        }
    }

    private suspend fun ensure(): Result<Eagle> {
        val key = secrets.get(Secret.PICOVOICE_ACCESS_KEY) ?: return Result.Unavailable("no Picovoice AccessKey")
        if (key != activeKey) {
            release()
            activeKey = key
            retryAt = 0L
            backoffMs = INITIAL_BACKOFF_MS
        }
        eagle?.let { return Result.Ok(it) }
        val now = System.currentTimeMillis()
        if (now < retryAt) return Result.Unavailable("Eagle failed to start; retrying in ${(retryAt - now) / 1000} s")
        return try {
            Eagle.Builder().setAccessKey(key).build(context).also {
                eagle = it
                backoffMs = INITIAL_BACKOFF_MS
                log.info("Eagle ${it.version} ready (minProcessSamples=${it.minProcessSamples}, ${it.sampleRate} Hz)")
            }.let { Result.Ok(it) }
        } catch (e: EagleException) {
            retryAt = now + backoffMs
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            log.error("Eagle init failed: ${e.javaClass.simpleName}: ${redact(e.message, key)}")
            Result.Unavailable("Eagle init failed (${e.javaClass.simpleName})")
        }
    }

    private fun release() {
        eagle?.delete()
        eagle = null
    }

    private companion object {
        const val INITIAL_BACKOFF_MS = 30_000L
        const val MAX_BACKOFF_MS = 10 * 60_000L
    }
}
