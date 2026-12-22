package com.nova.agent.voice

import com.nova.agent.voice.wake.HeldAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldAudioTest {
    private fun noise(level: Int, samples: Int = 512) = ShortArray(samples) { (if (it % 2 == 0) level else -level).toShort() }

    /** 1 s of quiet room, then 2 s of "Hey Nova". */
    private val before = noise(30, 16_000) + noise(3_000, 32_000)

    private fun held(vararg levels: Int) = HeldAudio().apply { levels.forEach { add(noise(it)) } }

    @Test fun `frames come back in order, once`() {
        val h = held(1, 2, 3)
        assertEquals(listOf(1, 2, 3), h.drain().map { it[0].toInt() })
        assertTrue(h.drain().isEmpty())
    }

    @Test fun `the oldest frames go first when it is full`() {
        val h = HeldAudio(maxFrames = 2).apply { listOf(1, 2, 3).forEach { add(noise(it)) } }
        assertEquals(listOf(2, 3), h.drain().map { it[0].toInt() })
    }

    @Test fun `someone who keeps talking is noticed`() = assertTrue(held(*IntArray(15) { 2_500 }).stillTalking(before))

    @Test fun `silence after the wake word means wait for the beep`() {
        assertFalse(held(*IntArray(15) { 30 }).stillTalking(before))
        // The end of "Nova", then a pause.
        assertFalse(held(2_500, 2_500, *IntArray(12) { 30 }).stillTalking(before))
    }

    @Test fun `too little audio to tell, or a loud room, is not talking`() {
        assertFalse(held(2_500, 2_500).stillTalking(before))
        assertFalse(HeldAudio().stillTalking(before))
        assertFalse(held(*IntArray(15) { 2_500 }).stillTalking(noise(2_000, 48_000)))
        assertFalse(held(*IntArray(15) { 2_500 }).stillTalking(ShortArray(0)))
    }
}
