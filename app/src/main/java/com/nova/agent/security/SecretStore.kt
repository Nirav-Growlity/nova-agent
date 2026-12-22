package com.nova.agent.security

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class Secret(val prefKey: String) {
    CLAUDE_API_KEY("claude_api_key"),
}

private val Context.secretsDataStore by preferencesDataStore(name = "secrets")

/**
 * Stores API keys as AES-256/GCM ciphertext (Base64) in DataStore, encrypted with a Keystore
 * key. Values are never logged.
 */
class SecretStore(private val context: Context) {
    private val cipher = KeystoreCipher(KEY_ALIAS)

    suspend fun put(secret: Secret, value: String) {
        val trimmed = value.trim()
        context.secretsDataStore.edit { prefs ->
            if (trimmed.isEmpty()) prefs.remove(key(secret)) else prefs[key(secret)] = encrypt(trimmed)
        }
    }

    suspend fun get(secret: Secret): String? {
        val stored = context.secretsDataStore.data.first()[key(secret)] ?: return null
        return runCatching { decrypt(stored) }.getOrNull()
    }

    fun isSet(secret: Secret): Flow<Boolean> =
        context.secretsDataStore.data.map { it[key(secret)] != null }

    suspend fun clear(secret: Secret) {
        context.secretsDataStore.edit { it.remove(key(secret)) }
    }

    /** Deletes keys for services Nova no longer uses (Picovoice, until 0.7). Safe to call every start. */
    suspend fun deleteRetired() {
        val stored = context.secretsDataStore.data.first()
        if (RETIRED.any { stored[it] != null }) context.secretsDataStore.edit { prefs -> RETIRED.forEach { prefs.remove(it) } }
    }

    private fun key(secret: Secret) = stringPreferencesKey(secret.prefKey)

    private fun encrypt(plain: String): String =
        Base64.encodeToString(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)

    private fun decrypt(encoded: String): String =
        String(cipher.decrypt(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)

    private companion object {
        /** Unchanged since M1, so keys saved by earlier builds still decrypt. */
        const val KEY_ALIAS = "nova_secrets_v1"
        val RETIRED = listOf(stringPreferencesKey("picovoice_access_key"))
    }
}
