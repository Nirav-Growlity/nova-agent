package com.nova.agent.voice

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerModelAssetTest {
    /** sherpa-onnx ends the whole app on a damaged model file, so a bad copy must never ship. */
    @Test fun `the voice check model is the file it should be`() {
        val bytes = File("src/main/assets/speaker/campplus_en_voxceleb.onnx").readBytes()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5", sha)
    }
}
