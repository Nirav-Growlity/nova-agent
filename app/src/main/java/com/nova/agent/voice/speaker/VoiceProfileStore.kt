package com.nova.agent.voice.speaker

import android.content.Context
import com.nova.agent.security.KeystoreCipher
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Plaintext layout of a stored voiceprint: magic, Eagle version that made it, profile bytes. */
object VoiceprintFormat {
    private const val MAGIC = 0x4E565031 // "NVP1"

    data class Voiceprint(val eagleVersion: String, val profile: ByteArray)

    fun encode(print: Voiceprint): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeUTF(print.eagleVersion)
            out.writeInt(print.profile.size)
            out.write(print.profile)
        }
        bytes.toByteArray()
    }

    fun decode(data: ByteArray): Voiceprint = DataInputStream(data.inputStream()).use { input ->
        require(input.readInt() == MAGIC) { "not a Nova voiceprint" }
        val version = input.readUTF()
        val size = input.readInt()
        require(size in 1..MAX_PROFILE_BYTES) { "bad profile size $size" }
        Voiceprint(version, ByteArray(size).also { input.readFully(it) })
    }

    /** Profiles from another major Eagle version can't be compared; the user re-enrolls. */
    fun compatible(storedVersion: String, runningVersion: String): Boolean =
        storedVersion.substringBefore('.') == runningVersion.substringBefore('.')

    private const val MAX_PROFILE_BYTES = 1 shl 20
}

/**
 * Voiceprints are biometric data: each is encrypted with its own Keystore key and kept in
 * app-private storage, which backup and device transfer already exclude
 * (res/xml/data_extraction_rules.xml). Nothing about them is logged.
 */
class VoiceProfileStore(context: Context) {
    private val dir = File(context.filesDir, "voice")
    private val cipher = KeystoreCipher(KEY_ALIAS)

    private val _enrolled = MutableStateFlow(scan())
    /** Kinds that have a file on disk (whether or not it still decrypts). */
    val enrolled: StateFlow<Set<VoiceProfileKind>> = _enrolled

    sealed class Loaded {
        data class Ok(val kind: VoiceProfileKind, val print: VoiceprintFormat.Voiceprint) : Loaded()
        /** Present but unusable (Keystore key invalidated, corrupt file): needs re-enrolling. */
        data class Unreadable(val kind: VoiceProfileKind, val reason: String) : Loaded()
    }

    suspend fun load(kind: VoiceProfileKind): Loaded? = withContext(Dispatchers.IO) {
        val file = File(dir, kind.fileName)
        if (!file.exists()) return@withContext null
        try {
            Loaded.Ok(kind, VoiceprintFormat.decode(cipher.decrypt(file.readBytes())))
        } catch (e: Exception) {
            Loaded.Unreadable(kind, e.javaClass.simpleName)
        }
    }

    suspend fun save(kind: VoiceProfileKind, print: VoiceprintFormat.Voiceprint) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${kind.fileName}.tmp")
        tmp.writeBytes(cipher.encrypt(VoiceprintFormat.encode(print)))
        check(tmp.renameTo(File(dir, kind.fileName))) { "couldn't save voiceprint" }
        _enrolled.value = scan()
    }

    suspend fun delete(kind: VoiceProfileKind) = withContext(Dispatchers.IO) {
        File(dir, kind.fileName).delete()
        _enrolled.value = scan()
    }

    private fun scan(): Set<VoiceProfileKind> =
        VoiceProfileKind.entries.filter { File(dir, it.fileName).exists() }.toSet()

    private companion object {
        const val KEY_ALIAS = "nova_voiceprints_v1"
    }
}
