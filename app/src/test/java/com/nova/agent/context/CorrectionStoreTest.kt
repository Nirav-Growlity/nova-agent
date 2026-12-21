package com.nova.agent.context

import com.nova.agent.core.EventLog
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The learned-names store after a restart: reads wait for the file, and an early write can't clobber it. */
class CorrectionStoreTest {
    private val dir: File = Files.createTempDirectory("nova-corrections").toFile()
    private val shooty = Correction(CorrectionKind.CONTACT, "shooty", "Shruti Rao")
    private val hoem = Correction(CorrectionKind.PLACE, "hoem", "Home")

    @Test fun `learned names survive a restart and the file is encrypted`() = runTest {
        val sealer = TestSealer()
        CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO).add(shooty)
        assertFalse(String(File(dir, CorrectionStore.FILE).readBytes(), Charsets.ISO_8859_1).contains("Shruti"))
        val second = CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        assertEquals(mapOf("shooty" to "Shruti Rao"), second.aliases(CorrectionKind.CONTACT))
    }

    @Test fun `aliases read right after a restart wait for the file to load`() = runTest {
        val sealer = TestSealer()
        CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO).add(shooty)
        // The load is queued, not run: before the fix this read returned an empty map.
        val second = CorrectionStore(dir, this, EventLog(), sealer, StandardTestDispatcher(testScheduler))
        assertEquals(mapOf("shooty" to "Shruti Rao"), second.aliases(CorrectionKind.CONTACT))
    }

    @Test fun `a correction learned before the file loads is added, not written over it`() = runTest {
        val sealer = TestSealer()
        CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO).add(shooty)
        val second = CorrectionStore(dir, this, EventLog(), sealer, StandardTestDispatcher(testScheduler))
        second.add(hoem)
        val third = CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        third.awaitLoaded()
        assertEquals(listOf(shooty, hoem), third.all.value)
    }

    @Test fun `the store reads the file the old store wrote`() = runTest {
        // Same Keystore alias and byte layout as v0.6: the sealed text of Corrections.encode.
        val sealer = TestSealer()
        File(dir, CorrectionStore.FILE).apply { parentFile?.mkdirs() }.writeBytes(sealer.seal(Corrections.encode(listOf(shooty, hoem)).encodeToByteArray()))
        val store = CorrectionStore(dir, this, EventLog(), sealer, Dispatchers.IO)
        assertEquals(mapOf("hoem" to "Home"), store.aliases(CorrectionKind.PLACE))
    }
}
