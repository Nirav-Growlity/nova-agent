package com.nova.agent.voice.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A tiny voice file: 2 voices, a 1×2 sound table and a 1×1 pace table each. */
class VoiceBlendTest {
    private fun file(voices: Long, vararg values: Float): ByteArray =
        ByteBuffer.allocate(48 + values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            longArrayOf(voices, 1, 2, voices, 1, 1).forEach(::putLong)
            values.forEach(::putFloat)
        }.array()

    private val two = file(2, 0f, 10f, 4f, 20f, /* pace */ 1f, 3f)

    @Test fun `a blend is the weighted average, added after the model's own voices`() = assertArrayEquals(
        file(3, 0f, 10f, 4f, 20f, /* blend */ 1f, 12.5f, /* pace */ 1f, 3f, 1.5f),
        VoiceBlend.append(two, listOf(Blend(first = 0, second = 1, share = 0.75f))),
    )

    @Test fun `no blends leaves the file as it is`() = assertArrayEquals(two, VoiceBlend.append(two, emptyList()))

    @Test fun `a damaged file or an unknown voice is refused, never handed to native code`() {
        assertThrows(IllegalArgumentException::class.java) { VoiceBlend.append(two.copyOf(two.size - 4), emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { VoiceBlend.append(ByteArray(10), emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { VoiceBlend.append(two, listOf(Blend(0, 2, 0.5f))) }
    }
}
