package com.nova.agent.context

import com.nova.agent.core.EventLog
import com.nova.agent.security.Sealer
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AES-GCM with an in-memory key: the same format KeystoreCipher writes, without the Android Keystore. */
class TestSealer(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : Sealer {
    override fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return c.iv + c.doFinal(plain)
    }
    override fun open(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
}

class MemoryStoreTest {
    private val dir: File = Files.createTempDirectory("nova-memory").toFile()
    private val gym = Fact(FactKind.PLACE, "gym", "Cult, HSR Layout", 1)
    private val boss = Fact(FactKind.PERSON, "boss", "Rahul Verma", 2)

    @Test fun `facts survive a restart and the file is encrypted`() = runTest {
        val sealer = TestSealer()
        val first = MemoryStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        first.put(gym)
        first.put(boss)
        val bytes = File(dir, MemoryStore.FILE).readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("HSR Layout"))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Rahul"))

        val second = MemoryStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        second.awaitLoaded()
        assertEquals(listOf(gym, boss), second.all.value)
    }

    @Test fun `a write right after start keeps what was already stored`() = runTest {
        val sealer = TestSealer()
        MemoryStore(dir, this, EventLog(), sealer, Dispatchers.IO).put(gym)
        val again = MemoryStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        again.put(boss) // no awaitLoaded(): the write must wait for the load itself
        assertEquals(listOf(gym, boss), again.all.value)
    }

    @Test fun `an unreadable file is set aside, not overwritten`() = runTest {
        MemoryStore(dir, this, EventLog(), TestSealer(), Dispatchers.IO).put(gym)
        val other = MemoryStore(dir, this, EventLog(), TestSealer(), Dispatchers.IO) // different key
        other.awaitLoaded()
        assertTrue(other.all.value.isEmpty())
        assertTrue(File(dir, MemoryStore.FILE + ".bad").exists())
        other.put(boss)
        assertEquals(listOf(boss), other.all.value)
        other.clear() // Forget everything removes the set-aside copy too
        assertFalse(File(dir, MemoryStore.FILE + ".bad").exists())
    }

    @Test fun `remove, replace and clear`() = runTest {
        val store = MemoryStore(dir, this, EventLog(), TestSealer(), Dispatchers.IO)
        store.put(gym); store.put(boss)
        store.remove(gym)
        assertEquals(listOf(boss), store.all.value)
        val moved = boss.copy(value = "Anita Rao")
        store.replace(boss, moved)
        assertEquals(listOf(moved), store.all.value)
        store.clear()
        assertTrue(store.all.value.isEmpty())
        assertFalse(File(dir, MemoryStore.FILE).exists())
    }
}
