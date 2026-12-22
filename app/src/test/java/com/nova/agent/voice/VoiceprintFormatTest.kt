package com.nova.agent.voice

import android.media.AudioDeviceInfo
import com.nova.agent.voice.speaker.MicKind
import com.nova.agent.voice.speaker.OutdatedVoiceprintException
import com.nova.agent.voice.speaker.UtteranceBuffer
import com.nova.agent.voice.speaker.VoiceProfileKind
import com.nova.agent.voice.speaker.VoiceprintFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException

class VoiceprintFormatTest {

    /** Byte for byte what Nova 0.7 and older wrote for a Picovoice Eagle voiceprint. */
    private fun eaglePrint() = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).run {
            writeInt(0x4E565031)
            writeUTF("3.0.2")
            writeInt(4)
            write(byteArrayOf(1, 2, 3, 4))
        }
    }.toByteArray()

    @Test
    fun roundTrips() {
        val print = VoiceprintFormat.Voiceprint("model-a", floatArrayOf(0.6f, -0.8f))
        val back = VoiceprintFormat.decode(VoiceprintFormat.encode(print))
        assertEquals("model-a", back.modelId)
        assertArrayEquals(print.vector, back.vector, 0f)
    }

    @Test(expected = OutdatedVoiceprintException::class)
    fun eagleVoiceprintIsRecognisedAsOutdated() {
        VoiceprintFormat.decode(eaglePrint())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsForeignData() {
        VoiceprintFormat.decode(byteArrayOf(0, 0, 0, 0, 0, 0))
    }

    @Test(expected = EOFException::class)
    fun rejectsATruncatedFile() {
        val whole = VoiceprintFormat.encode(VoiceprintFormat.Voiceprint("model-a", FloatArray(8) { 1f }))
        VoiceprintFormat.decode(whole.copyOf(whole.size - 5))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBrokenNumbers() {
        VoiceprintFormat.decode(VoiceprintFormat.encode(VoiceprintFormat.Voiceprint("model-a", floatArrayOf(1f, Float.NaN))))
    }

    @Test
    fun onlyTheSameModelIsCompatible() {
        val print = VoiceprintFormat.Voiceprint("model-a", floatArrayOf(1f))
        assertTrue(VoiceprintFormat.compatible(print, "model-a"))
        assertFalse(VoiceprintFormat.compatible(print, "model-b"))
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
}
