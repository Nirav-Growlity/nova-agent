package com.nova.agent.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceChoiceTest {
    private var clock = 0L
    private val choice = VoiceChoice { clock }

    @Test fun `the downloaded voice speaks only when it is there and picked`() {
        assertEquals(VoiceEngine.NOVA, choice.next(SpeakingVoice.F1, modelReady = true))
        assertEquals(VoiceEngine.ANDROID, choice.next(SpeakingVoice.F1, modelReady = false))
        assertEquals(VoiceEngine.ANDROID, choice.next(SpeakingVoice.ANDROID, modelReady = true))
    }

    @Test fun `one failure is forgiven, two in a row rest the voice until reset`() {
        choice.trouble()
        assertEquals(VoiceEngine.NOVA, choice.next(SpeakingVoice.F1, true))
        choice.worked()
        choice.trouble()
        assertFalse(choice.resting.value)
        choice.trouble()
        assertTrue(choice.resting.value)
        assertEquals(VoiceEngine.ANDROID, choice.next(SpeakingVoice.F1, true))
        choice.reset()
        assertEquals(VoiceEngine.NOVA, choice.next(SpeakingVoice.F1, true))
    }

    @Test fun `a rested voice is tried again after a while, and rests at once if it fails again`() {
        repeat(2) { choice.trouble() }
        clock += VoiceChoice.REST_MS - 1
        assertEquals(VoiceEngine.ANDROID, choice.next(SpeakingVoice.F1, true))
        clock += 1
        assertEquals(VoiceEngine.NOVA, choice.next(SpeakingVoice.F1, true))
        choice.trouble()
        assertEquals(VoiceEngine.ANDROID, choice.next(SpeakingVoice.F1, true))
    }

    private fun voice(name: String, country: String = "US", quality: Int = 400, network: Boolean = false, installed: Boolean = true, language: String = "en") =
        InstalledVoice(name, language, country, quality, network, installed)

    @Test fun `the best installed offline English voice wins`() = assertEquals(
        "gb-high",
        AndroidVoicePick.best(
            listOf(
                voice("us-default"), voice("gb-high", "GB", 500), voice("us-net", quality = 500, network = true),
                voice("us-missing", quality = 500, installed = false), voice("hi-high", "IN", 500, language = "hi"),
            ),
            current = "us-default",
        ),
    )

    @Test fun `at equal quality the default stays, then US, Indian and British English`() {
        val voices = listOf(voice("gb", "GB"), voice("in", "IN"), voice("us-b"), voice("us-a"))
        assertEquals("in", AndroidVoicePick.best(voices, current = "in"))
        assertEquals("us-a", AndroidVoicePick.best(voices, current = null))
        assertEquals("in", AndroidVoicePick.best(voices.filterNot { it.country == "US" }, current = null))
    }

    @Test fun `no usable voice keeps the engine's default`() =
        assertNull(AndroidVoicePick.best(listOf(voice("net", network = true)), current = "x"))

    @Test fun `voices and files are what the model has`() {
        val sids = SpeakingVoice.entries.mapNotNull { it.sid }
        assertEquals(sids.size, sids.toSet().size)
        assertEquals(10, SpeakingVoice.MODEL_VOICES)
        assertTrue(sids.all { it in 0 until SpeakingVoice.MODEL_VOICES + SpeakingVoice.blends.size })
        SpeakingVoice.entries.filter { it.blend != null }.forEach { assertTrue(it.name, it.sid!! >= SpeakingVoice.MODEL_VOICES) }
        assertEquals(SpeakingVoice.entries.size, SpeakingVoice.entries.map { it.title }.toSet().size)
        assertEquals(40, NovaVoiceModel.REVISION.length)
        NovaVoiceModel.FILES.forEach { f ->
            assertTrue(NovaVoiceModel.url(f).startsWith("https://huggingface.co/${NovaVoiceModel.REPO}/resolve/${NovaVoiceModel.REVISION}/"))
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals(139.0, NovaVoiceModel.totalBytes / 1_048_576.0, 1.0)
    }
}
