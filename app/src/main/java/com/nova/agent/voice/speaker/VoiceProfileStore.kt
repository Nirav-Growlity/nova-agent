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

/** A voiceprint Nova can't use any more, e.g. one recorded with Picovoice Eagle. */
class OutdatedVoiceprintException(message: String) : IllegalArgumentException(message)

/** Plaintext layout of a stored voiceprint: magic, id of the model that made it, the embedding. */
object VoiceprintFormat {
    /** "NVP1": a Picovoice Eagle profile (Nova 0.7 and older). It means nothing to another model. */
    private const val EAGLE_MAGIC = 0x4E565031
    private const val MAGIC = 0x4E565032 // "NVP2"

    class Voiceprint(val modelId: String, val vector: FloatArray)

    fun encode(print: Voiceprint): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeUTF(print.modelId)
            out.writeInt(print.vector.size)
            print.vector.forEach(out::writeFloat)
        }
        bytes.toByteArray()
    }

    fun decode(data: ByteArray): Voiceprint = DataInputStream(data.inputStream()).use { input ->
        val magic = input.readInt()
        if (magic == EAGLE_MAGIC) throw OutdatedVoiceprintException("recorded with the old voice check")
        require(magic == MAGIC) { "not a Nova voiceprint" }
        val model = input.readUTF()
        val size = input.readInt()
        require(size in 1..MAX_DIM) { "bad voiceprint size $size" }
        Voiceprint(model, FloatArray(size) { input.readFloat().also { x -> require(x.isFinite()) { "damaged voiceprint" } } })
    }

    /** Embeddings from different models can't be compared; the user re-enrolls. */
    fun compatible(print: Voiceprint, runningModelId: String): Boolean = print.modelId == runningModelId

    private const val MAX_DIM = 4096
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
        /** Present but unusable (Eagle voiceprint, Keystore key invalidated, corrupt file): needs re-enrolling. */
        data class Unreadable(val kind: VoiceProfileKind, val reason: String) : Loaded()
    }

    suspend fun load(kind: VoiceProfileKind): Loaded? = withContext(Dispatchers.IO) {
        val file = File(dir, kind.fileName)
        if (!file.exists()) return@withContext null
        try {
            Loaded.Ok(kind, VoiceprintFormat.decode(cipher.decrypt(file.readBytes())))
        } catch (e: OutdatedVoiceprintException) {
            Loaded.Unreadable(kind, e.message.orEmpty())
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
