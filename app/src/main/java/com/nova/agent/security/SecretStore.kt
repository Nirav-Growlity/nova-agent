package com.nova.agent.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class Secret(val prefKey: String) {
    CLAUDE_API_KEY("claude_api_key"),
    PICOVOICE_ACCESS_KEY("picovoice_access_key"),
}

private val Context.secretsDataStore by preferencesDataStore(name = "secrets")

/**
 * Stores API keys as AES-256/GCM ciphertext in DataStore. The AES key never leaves the
 * Android Keystore (hardware-backed where the device supports it). Values are never logged.
 */
class SecretStore(private val context: Context) {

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

    private fun key(secret: Secret) = stringPreferencesKey(secret.prefKey)

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, IV_BYTES)
        val ciphertext = bytes.copyOfRange(IV_BYTES, bytes.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun masterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "nova_secrets_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
