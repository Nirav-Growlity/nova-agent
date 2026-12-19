package com.nova.agent.voice.whisper

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GainTest {
    private fun dbfs(x: FloatArray) = 20 * log10(sqrt(x.sumOf { (it * it).toDouble() } / x.size))

    @Test
    fun liftsAWhisperToTheTarget() {
        val result = Gain.normalize(Signals.whisper(1.0, -45.0))
        assertEquals(25.0, result.gainDb, 1.0)
        // Noise peaks reach the soft limiter, which shaves a little off the level.
        assertEquals(-20.0, dbfs(result.samples), 1.5)
    }

    @Test
    fun measuresTheSpeechNotTheSilenceAroundIt() {
        val clip = Signals.concat(Signals.silence(2.0), Signals.voiced(0.5, -40.0), Signals.silence(2.0))
        assertEquals(20.0, Gain.normalize(clip).gainDb, 1.0)
    }

    @Test
    fun neverTurnsLoudAudioDown() {
        val loud = Signals.voiced(0.5, -15.0)
        val result = Gain.normalize(loud)
        assertEquals(0.0, result.gainDb, 0.0)
        assertEquals(loud[100] / 32768f, result.samples[100], 1e-6f)
    }

    @Test
    fun capsTheGain() {
        assertEquals(Gain.MAX_GAIN_DB, Gain.normalize(Signals.whisper(1.0, -80.0)).gainDb, 0.0)
    }

    @Test
    fun silenceStaysSilent() {
        val result = Gain.normalize(ShortArray(16_000))
        assertTrue(result.samples.all { it == 0f })
    }

    @Test
    fun softLimitStaysInRangeAndKeepsOrder() {
        var previous = -2f
        var x = -8f
        while (x <= 8f) {
            val y = Gain.softLimit(x)
            assertTrue(abs(y) <= 1f)
            assertTrue(y >= previous)
            previous = y
            x += 0.01f
        }
        assertEquals(0.3f, Gain.softLimit(0.3f), 0f)
    }
}
