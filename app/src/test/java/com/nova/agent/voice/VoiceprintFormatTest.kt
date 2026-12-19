package com.nova.agent.voice

import android.media.AudioDeviceInfo
import com.nova.agent.voice.speaker.MicKind
import com.nova.agent.voice.speaker.UtteranceBuffer
import com.nova.agent.voice.speaker.VoiceProfileKind
import com.nova.agent.voice.speaker.VoiceprintFormat
import com.nova.agent.voice.speaker.redact
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceprintFormatTest {

    @Test
    fun roundTrips() {
        val print = VoiceprintFormat.Voiceprint("3.0.2", byteArrayOf(1, 2, 3, 4))
        val back = VoiceprintFormat.decode(VoiceprintFormat.encode(print))
        assertEquals("3.0.2", back.eagleVersion)
        assertArrayEquals(print.profile, back.profile)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsForeignData() {
        VoiceprintFormat.decode(byteArrayOf(0, 0, 0, 0, 0, 0))
    }

    @Test
    fun onlySameMajorEagleVersionIsCompatible() {
        assertTrue(VoiceprintFormat.compatible("3.0.2", "3.1.0"))
        assertFalse(VoiceprintFormat.compatible("2.0.0", "3.0.2"))
    }

    @Test
    fun headsetDeviceTypesMapToTheEarphoneMic() {
        assertEquals(MicKind.HEADSET, MicKind.ofDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(MicKind.HEADSET, MicKind.ofDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals(MicKind.HEADSET, MicKind.ofDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(MicKind.PHONE, MicKind.ofDeviceType(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals(MicKind.PHONE, MicKind.ofDeviceType(null))
    }

    @Test
    fun eachMicHasANormalAndAWhisperVoiceprint() {
        MicKind.entries.forEach { mic -> assertEquals(2, VoiceProfileKind.forMic(mic).map { it.style }.toSet().size) }
        assertEquals(4, VoiceProfileKind.entries.map { it.fileName }.toSet().size)
    }

    @Test
    fun utteranceBufferKeepsTheStartAndCaps() {
        val b = UtteranceBuffer(5)
        b.append(shortArrayOf(1, 2, 3))
        b.append(shortArrayOf(4, 5, 6, 7))
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5), b.toArray())
    }

    @Test
    fun accessKeyIsRedactedFromErrorMessages() {
        assertEquals("AccessKey '[AccessKey]' is invalid", redact("AccessKey 'abc123' is invalid", "abc123"))
        assertEquals("", redact(null, "abc123"))
    }
}
