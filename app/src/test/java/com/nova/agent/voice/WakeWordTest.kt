package com.nova.agent.voice

import com.nova.agent.voice.wake.HeyNovaWakeWord
import com.nova.agent.voice.wake.SpeechGate
import com.nova.agent.voice.wake.WakeNet
import com.nova.agent.voice.wake.WakeStats
import com.nova.agent.voice.wake.WakeThreshold
import com.nova.agent.voice.wake.WakeTrigger
import com.nova.agent.voice.wake.WakeWeights
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the shipped model file. The fixtures are synthetic voices, scored by the original ONNX model. */
class WakeWordTest {
    private class Fixture(val pcm: ShortArray, val embeddings: List<FloatArray>, val scores: FloatArray)

    private val weights = File("src/main/assets/${WakeWeights.ASSET}").inputStream().use(WakeWeights::read)

    private fun fixture(name: String): Fixture =
        DataInputStream(javaClass.getResourceAsStream("/wake/$name.bin")!!.buffered()).use { input ->
            val samples = input.readInt()
            val embeddings = input.readInt()
            val scores = input.readInt()
            Fixture(
                ShortArray(samples) { input.readShort() },
                List(embeddings) { FloatArray(96) { input.readFloat() } },
                FloatArray(scores) { input.readFloat() },
            )
        }

    private fun engine(sensitivity: Float = 0.5f, onStats: (WakeStats) -> Unit = {}) =
        HeyNovaWakeWord(WakeNet(weights), sensitivity, onStats = onStats)

    /** Frame index of the first detection, or null. */
    private fun HeyNovaWakeWord.firstHit(pcm: ShortArray): Int? =
        (0..pcm.size - frameLength step frameLength).firstOrNull { process(pcm.copyOfRange(it, it + frameLength)) }?.div(frameLength)

    private fun quiet(samples: Int): ShortArray = java.util.Random(1).let { r -> ShortArray(samples) { (r.nextGaussian() * 10).toInt().toShort() } }

    @Test
    fun `embeddings and scores match the original model`() {
        for (name in listOf("hey_nova", "near_miss")) {
            val f = fixture(name)
            val embeddings = WakeNet(weights).embed(f.pcm)
            assertEquals(f.embeddings.size, embeddings.size)
            f.embeddings.forEachIndexed { i, want ->
                want.indices.forEach { assertEquals("$name $i/$it", want[it], embeddings[i][it], 0.02f) }
            }
            val scores = buildList { WakeNet(weights).push(f.pcm) { add(it) } }
            assertEquals(f.scores.size, scores.size)
            scores.forEachIndexed { i, score -> assertEquals("$name score $i", f.scores[i], score, 0.01f) }
        }
    }

    @Test
    fun `chunk size does not change the scores, and reset starts afresh`() {
        val pcm = fixture("hey_nova").pcm
        val net = WakeNet(weights)
        val whole = buildList { net.push(pcm) { add(it) } }
        net.reset()
        val chunked = buildList { for (i in pcm.indices step 333) net.push(pcm.copyOfRange(i, minOf(i + 333, pcm.size))) { add(it) } }
        assertEquals(whole, chunked)
    }

    @Test
    fun `hears Hey Nova once and ignores a near miss`() {
        val engine = engine()
        val hey = fixture("hey_nova").pcm
        val frame = engine.firstHit(hey)
        assertTrue("not heard", frame != null)
        assertTrue(engine.lastScore >= WakeThreshold.of(0.5f))
        val rest = hey.copyOfRange((frame!! + 1) * engine.frameLength, hey.size)
        assertEquals("fired twice", null, engine.firstHit(rest))
        assertEquals(null, engine().firstHit(fixture("near_miss").pcm))
        // It must keep working: the same words a moment later wake it again.
        engine.firstHit(quiet(16_000 * 3))
        assertTrue(engine.firstHit(hey) != null)
    }

    @Test
    fun `quiet in front does not clip Hey, because the lead-in is replayed`() {
        val engine = engine()
        val stats = mutableListOf<WakeStats>()
        assertEquals(null, engine.firstHit(quiet(16_000 * 20)))
        assertTrue(engine.firstHit(fixture("hey_nova").pcm) != null)

        val idle = engine { stats += it }
        assertEquals(null, idle.firstHit(quiet(16_000 * 601)))
        assertEquals(1, stats.size)
        assertTrue("network ran ${stats[0].activeMs} ms in a quiet room", stats[0].activeMs < 6_000)
    }

    @Test
    fun `runs much faster than real time`() {
        val pcm = fixture("hey_nova").pcm
        val net = WakeNet(weights)
        repeat(3) { net.push(pcm) {} }
        val start = System.nanoTime()
        repeat(10) { net.push(pcm) {} }
        val share = (System.nanoTime() - start) / 1e9 / (10.0 * pcm.size / WakeNet.SAMPLE_RATE)
        println("Wake network: %.1f%% of one core on this machine".format(share * 100))
        assertTrue("$share of real time", share < 0.5)
    }

    @Test
    fun `silence and digital zero never trigger`() {
        assertEquals(null, engine(0.95f).firstHit(ShortArray(16_000 * 5)))
        assertEquals(null, engine(0.95f).firstHit(quiet(16_000 * 5)))
    }

    @Test
    fun `gate opens on a rise, holds, then learns a steady noise`() {
        val gate = SpeechGate()
        repeat(100) { assertEquals(SpeechGate.State.CLOSED, gate.offer(-70.0, 32.0)) }
        assertEquals(SpeechGate.State.OPENED, gate.offer(-40.0, 32.0))
        assertEquals(SpeechGate.State.OPEN, gate.offer(-70.0, 32.0))
        repeat(60) { gate.offer(-70.0, 32.0) }
        assertEquals(SpeechGate.State.CLOSED, gate.offer(-70.0, 32.0))
        // A fan at -45 dB opens it at first and stops doing so within a minute.
        repeat(60_000 / 32) { gate.offer(-45.0, 32.0) }
        assertEquals(SpeechGate.State.CLOSED, gate.offer(-45.0, 32.0))
    }

    @Test
    fun `gate never treats loud speech in the first frame as background`() {
        assertEquals(SpeechGate.State.OPENED, SpeechGate().offer(-20.0, 32.0))
    }

    @Test
    fun `higher sensitivity never needs a higher score`() {
        val thresholds = (0..100).map { WakeThreshold.of(it / 100f) }
        assertTrue(thresholds.zipWithNext().all { (a, b) -> b <= a })
        assertTrue(thresholds.all { it > 0f && it < 1f })
        assertTrue(thresholds.first() > thresholds.last())
        assertEquals("the default the README's numbers are for", 0.8f, WakeThreshold.of(0.5f), 1e-6f)
    }

    @Test
    fun `one high score alone is not enough`() {
        val trigger = WakeTrigger(0.6f)
        assertFalse(trigger.offer(1f))
        assertFalse(trigger.offer(0f))
        assertFalse(trigger.offer(0.6f))
        assertTrue(trigger.offer(0.7f))
        trigger.reset()
        assertFalse(trigger.offer(1f))
    }

    @Test
    fun `a damaged model file is refused`() {
        assertThrows(IllegalArgumentException::class.java) { WakeWeights.read(ByteArrayInputStream(ByteArray(64))) }
        assertThrows(java.io.EOFException::class.java) {
            WakeWeights.read(File("src/main/assets/${WakeWeights.ASSET}").readBytes().copyOf(500_000).inputStream())
        }
    }

    @Test
    fun `stats read as a sentence`() {
        val text = WakeStats(heardMs = 600_000, activeMs = 60_000, cpuMs = 3_000, bestMiss = 0.31f).describe()
        assertTrue(text, abs(text.indexOf("10%")) > 0 && "0.5%" in text && "0.31" in text)
    }
}
