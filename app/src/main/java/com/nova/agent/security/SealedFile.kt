package com.nova.agent.security

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Encrypts and decrypts whole files. [KeystoreCipher] in the app; a plain AES-GCM key in unit tests. */
interface Sealer {
    fun seal(plain: ByteArray): ByteArray

    /** Throws if the data was tampered with or the key is gone. */
    fun open(sealed: ByteArray): ByteArray
}

/**
 * One encrypted text file, written atomically (temp file + rename). A file that can't be decrypted
 * is moved aside to `.bad` instead of being overwritten later, so nothing is silently lost.
 */
class SealedFile(val file: File, private val sealer: Sealer) {
    /** The decrypted text, or null when there is no file yet. Throws when it can't be decrypted. */
    fun read(): String? = if (file.exists()) sealer.open(file.readBytes()).decodeToString() else null

    fun write(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(sealer.seal(text.encodeToByteArray()))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Deletes the file and any set-aside `.bad` copy ("Forget everything" means all of it). */
    fun delete() {
        file.delete()
        File(file.path + ".bad").delete()
    }

    /** Moves an unreadable file out of the way (replacing an older `.bad`). */
    fun quarantine() {
        val bad = File(file.path + ".bad")
        bad.delete()
        if (!file.renameTo(bad)) file.delete()
    }
}
