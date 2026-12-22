package com.nova.agent.voice.wake

import android.content.Context
import com.nova.agent.voice.whisper.AudioFeatures

/** What the detector did since the last report. Logged to Debug, for tuning and battery checks. */
data class WakeStats(
    val heardMs: Long,
    /** Audio the network actually ran on; the rest was too quiet to bother. */
    val activeMs: Long,
    val cpuMs: Long,
    /** Best score that did not trigger. */
    val bestMiss: Float,
) {
    fun describe(): String = "%.0f min heard, network on %.0f%%, CPU %.1f%% of one core, best non-trigger %.2f".format(
        heardMs / 60_000.0, 100.0 * activeMs / maxOf(1, heardMs), 100.0 * cpuMs / maxOf(1, heardMs), bestMiss,
    )
}

/**
 * "Hey Nova", detected on the phone with no account or key. [WakeNet] scores the last two seconds
 * every 80 ms; [SpeechGate] keeps it off while the room is quiet. When the gate opens, the lead-in
 * buffer is replayed first, so the network hears the start of "Hey" and what came before it.
 */
class HeyNovaWakeWord internal constructor(
    private val net: WakeNet,
    sensitivity: Float,
    private val cpuNanos: () -> Long = { 0L },
    private val onStats: (WakeStats) -> Unit = {},
) : WakeWordEngine {

    override val keywordPhrase = PHRASE
    override val sampleRate = WakeNet.SAMPLE_RATE
    override val frameLength = AudioFeatures.FRAME

    private val trigger = WakeTrigger(WakeThreshold.of(sensitivity))
    private val gate = SpeechGate()
    private val leadIn = AudioRingBuffer(LEAD_IN_SAMPLES)
    private val frameMs = frameLength * 1000.0 / sampleRate

    private var heardMs = 0.0
    private var activeMs = 0.0
    private var cpu = 0L
    private var bestMiss = 0f

    override var lastScore = 0f
        private set

    override fun process(frame: ShortArray): Boolean {
        val start = cpuNanos()
        leadIn.write(frame)
        heardMs += frameMs
        val hit = when (gate.offer(AudioFeatures.dbfs(frame), frameMs)) {
            SpeechGate.State.CLOSED -> false
            SpeechGate.State.OPEN -> { activeMs += frameMs; score(frame) }
            SpeechGate.State.OPENED -> {
                net.reset()
                trigger.reset()
                val lead = leadIn.snapshot()
                activeMs += lead.size * 1000.0 / sampleRate
                score(lead)
            }
        }
        cpu += cpuNanos() - start
        if (hit) reset() // the caller may keep feeding frames; the same "Hey Nova" must not fire twice
        if (heardMs >= STATS_EVERY_MS) report()
        return hit
    }

    private fun score(pcm: ShortArray): Boolean {
        var hit = false
        net.push(pcm) { score ->
            if (hit) return@push
            if (trigger.offer(score)) { hit = true; lastScore = trigger.level } else bestMiss = maxOf(bestMiss, trigger.level)
        }
        return hit
    }

    /** The network and trigger start afresh when the gate next opens. */
    override fun reset() {
        gate.close()
        leadIn.clear()
    }

    private fun report() {
        onStats(WakeStats(heardMs.toLong(), activeMs.toLong(), cpu / 1_000_000, bestMiss))
        heardMs = 0.0; activeMs = 0.0; cpu = 0; bestMiss = 0f
    }

    /** Nothing native to free. */
    override fun release() = Unit

    companion object {
        const val PHRASE = "Hey Nova"
        /** The network needs 1.98 s before its first score. */
        private const val LEAD_IN_SAMPLES = 16_000 * 22 / 10
        private const val STATS_EVERY_MS = 10 * 60_000.0

        fun create(context: Context, sensitivity: Float, onStats: (WakeStats) -> Unit): HeyNovaWakeWord {
            val weights = context.assets.open(WakeWeights.ASSET).use(WakeWeights::read)
            return HeyNovaWakeWord(WakeNet(weights), sensitivity, android.os.Debug::threadCpuTimeNanos, onStats)
        }
    }
}
