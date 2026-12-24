package com.nova.agent.voice.stt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenModelTest {
    @Test
    fun filesArePinnedAndChecked() {
        ListenModel.SOURCES.forEach { source ->
            assertTrue(source.repo, source.revision.matches(Regex("[0-9a-f]{40}")))
            ListenModel.FILES.forEach { f ->
                assertEquals("https://huggingface.co/${source.repo}/resolve/${source.revision}/${f.name}", ListenModel.url(f, source))
            }
        }
        ListenModel.FILES.forEach { f ->
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(f.bytes > 0)
        }
        assertEquals(ListenModel.FILES.size, ListenModel.FILES.map { it.name }.toSet().size)
        assertTrue(ListenModel.folder.endsWith(ListenModel.ENCODER.sha256.take(8)))
    }

    @Test
    fun sizeShownToTheUser() {
        assertEquals(130.0, ListenModel.totalBytes / 1_048_576.0, 1.0)
    }
}
