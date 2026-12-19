package com.nova.agent.voice.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperModelTest {
    @Test
    fun filesArePinnedAndChecked() {
        assertEquals(40, WhisperModel.REVISION.length)
        WhisperModel.FILES.forEach { f ->
            val url = WhisperModel.url(f)
            assertTrue(url, url.startsWith("https://huggingface.co/"))
            assertTrue(url, url.contains("/resolve/${WhisperModel.REVISION}/"))
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(f.bytes > 0)
        }
        assertEquals(WhisperModel.FILES.size, WhisperModel.FILES.map { it.name }.toSet().size)
        assertTrue(WhisperModel.folder.endsWith(WhisperModel.REVISION.take(8)))
    }

    @Test
    fun sizeShownToTheUser() {
        assertEquals(99.0, WhisperModel.totalBytes / 1_048_576.0, 1.0)
    }

    @Test
    fun hexMatchesSha256Format() {
        assertEquals("000fff7f80", byteArrayOf(0, 15, -1, 127, -128).toHex())
    }

    @Test
    fun cleansWhisperOutput() {
        assertNull(WhisperText.clean(""))
        assertNull(WhisperText.clean(" [BLANK_AUDIO] "))
        assertNull(WhisperText.clean("(whispering)"))
        assertNull(WhisperText.clean(" Thank you."))
        assertNull(WhisperText.clean("you"))
        assertNull(WhisperText.clean("Thanks for watching!"))
        assertEquals("open maps", WhisperText.clean("(whispering) open maps"))
        assertEquals("Navigate to Phoenix Mall.", WhisperText.clean(" Navigate to Phoenix Mall."))
        assertEquals("Thank you, call Mom.", WhisperText.clean("Thank you, call Mom."))
    }
}
