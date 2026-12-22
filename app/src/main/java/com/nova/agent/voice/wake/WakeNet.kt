package com.nova.agent.voice.wake

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max

/**
 * The "Hey Nova" network, in plain Kotlin: PCM → 32 log-mel bands every 10 ms → Google's
 * speech-embedding backbone (96 numbers every 80 ms) → a small classifier trained on "Hey Nova".
 *
 * Why not ONNX Runtime: the copy inside sherpa-onnx has no Java API, and Microsoft's Java library
 * links a differently versioned one, so it would add a second 28 MB runtime. The backbone is only
 * 20 small convolutions with no padding in time, so it can also run incrementally: each new 10 ms
 * row passes through once instead of recomputing the whole 0.8 s window every 80 ms, about 8 times
 * less work (≈70 million multiply-adds per second of audio). Being plain Kotlin, the shipped code
 * is what the unit tests check against the original ONNX model.
 *
 * Not thread-safe: one instance belongs to the mic thread.
 */
class WakeNet(private val weights: WakeWeights) {
    private val mel = MelFrontend(weights)
    private val backbone = Backbone(weights)
    private val head = WakeHead(weights)

    /** Feeds [length] samples and calls [onScore] (0–1) for every 80 ms step that has a full window. */
    fun push(pcm: ShortArray, length: Int = pcm.size, onScore: (Float) -> Unit) {
        mel.push(pcm, length) { row ->
            backbone.push(row)?.let { embedding -> head.push(embedding)?.let(onScore) }
        }
    }

    /** Only for the parity test: the raw embeddings. */
    internal fun embed(pcm: ShortArray): List<FloatArray> = buildList {
        mel.push(pcm, pcm.size) { row -> backbone.push(row)?.let { add(it.copyOf()) } }
    }

    fun reset() {
        mel.reset()
        backbone.reset()
        head.reset()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}

/** Named tensors from `assets/wake/hey_nova.bin` (big-endian floats, written by the training script). */
class WakeWeights private constructor(private val tensors: Map<String, Tensor>) {
    class Tensor(val dims: IntArray, val data: FloatArray)

    operator fun get(name: String): Tensor = requireNotNull(tensors[name]) { "wake model has no $name" }
    fun has(name: String) = name in tensors

    companion object {
        const val ASSET = "wake/hey_nova.bin"
        private const val MAGIC = 0x4E56574B // "NVWK"
        private const val VERSION = 1

        fun read(stream: InputStream): WakeWeights = DataInputStream(stream.buffered(1 shl 16)).use { input ->
            require(input.readInt() == MAGIC && input.readInt() == VERSION) { "not a Nova wake model" }
            WakeWeights(
                (0 until input.readInt()).associate {
                    val name = input.readUTF()
                    val dims = IntArray(input.readInt()) { input.readInt() }
                    val bytes = ByteArray(dims.fold(4) { a, b -> a * b })
                    input.readFully(bytes)
                    val data = FloatArray(bytes.size / 4)
                    ByteBuffer.wrap(bytes).asFloatBuffer().get(data)
                    name to Tensor(dims, data)
                }
            )
        }
    }
}

/** 25 ms Hann window every 10 ms → power spectrum → 32 mel bands → log10 + 2 (openWakeWord's scaling). */
internal class MelFrontend(weights: WakeWeights) {
    private val window = weights["window"].data
    private val filters = weights["mel"].data // BINS × BANDS
    private val ring = FloatArray(FFT)
    private var filled = 0
    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)
    private val row = FloatArray(BANDS)

    fun reset() { filled = 0 }

    inline fun push(pcm: ShortArray, length: Int, onRow: (FloatArray) -> Unit) {
        var from = 0
        while (from < length) {
            from += fill(pcm, from, length)
            if (ready()) onRow(next())
        }
    }

    @PublishedApi internal fun fill(pcm: ShortArray, from: Int, length: Int): Int {
        val n = minOf(FFT - filled, length - from)
        for (i in 0 until n) ring[filled + i] = pcm[from + i].toFloat()
        filled += n
        return n
    }

    @PublishedApi internal fun ready() = filled == FFT

    @PublishedApi internal fun next(): FloatArray {
        for (i in 0 until FFT) { re[i] = (ring[i] * window[i]).toDouble(); im[i] = 0.0 }
        ring.copyInto(ring, 0, HOP, FFT)
        filled = FFT - HOP
        fft(re, im)
        row.fill(0f)
        for (bin in 0 until BINS) {
            val power = (re[bin] * re[bin] + im[bin] * im[bin]).toFloat()
            for (band in 0 until BANDS) row[band] += power * filters[bin * BANDS + band]
        }
        for (band in 0 until BANDS) row[band] = log10(max(row[band], 1e-10f)) + 2f
        return row
    }

    companion object {
        const val FFT = 512
        const val HOP = 160
        const val BINS = FFT / 2 + 1
        const val BANDS = 32

        private val COS = DoubleArray(FFT / 2) { kotlin.math.cos(2 * Math.PI * it / FFT) }
        private val SIN = DoubleArray(FFT / 2) { -kotlin.math.sin(2 * Math.PI * it / FFT) }

        /** In-place radix-2 FFT of [FFT] points. */
        internal fun fft(re: DoubleArray, im: DoubleArray) {
            var j = 0
            for (i in 1 until FFT) {
                var bit = FFT shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    val r = re[i]; re[i] = re[j]; re[j] = r
                    val m = im[i]; im[i] = im[j]; im[j] = m
                }
            }
            var size = 2
            while (size <= FFT) {
                val half = size / 2
                val step = FFT / size
                for (start in 0 until FFT step size) {
                    for (k in 0 until half) {
                        val a = start + k
                        val b = a + half
                        val c = COS[k * step]
                        val s = SIN[k * step]
                        val r = re[b] * c - im[b] * s
                        val m = re[b] * s + im[b] * c
                        re[b] = re[a] - r; im[b] = im[a] - m
                        re[a] += r; im[a] += m
                    }
                }
                size *= 2
            }
        }
    }
}

/**
 * Google's speech_embedding backbone (Apache-2.0), run one mel row at a time. Rows are laid out
 * frequency × channels so the inner loop is a plain `y += a * x` over the output channels.
 */
internal class Backbone(weights: WakeWeights) {
    private val stages: List<Stage> = buildList {
        var bands = MelFrontend.BANDS
        POOL_AFTER.forEachIndexed { i, pool ->
            val conv = Conv(weights["conv$i.w"], if (weights.has("conv$i.b")) weights["conv$i.b"].data else null, bands, last = i == POOL_AFTER.lastIndex)
            add(conv)
            if (pool != null) {
                add(MaxPool(pool, bands, conv.outChannels))
                bands /= 2
            }
        }
    }

    /** Returns 96 numbers for every 8th row once 76 rows are in, else null. The array is reused. */
    fun push(row: FloatArray): FloatArray? {
        var x = row
        for (stage in stages) x = stage.push(x) ?: return null
        return x
    }

    fun reset() = stages.forEach { it.reset() }

    private interface Stage {
        fun push(row: FloatArray): FloatArray?
        fun reset()
    }

    /** Convolution over time × frequency: no padding in time, "same" padding in frequency. */
    private class Conv(weights: WakeWeights.Tensor, private val bias: FloatArray?, private val bands: Int, private val last: Boolean) : Stage {
        private val kt = weights.dims[0]
        private val kf = weights.dims[1]
        private val inChannels = weights.dims[2]
        val outChannels = weights.dims[3]
        private val w = weights.data
        private val rows = Array(kt) { FloatArray(bands * inChannels) }
        private var seen = 0
        private val out = FloatArray(bands * outChannels)

        override fun reset() { seen = 0 }

        override fun push(row: FloatArray): FloatArray? {
            row.copyInto(rows[seen % kt])
            seen++
            if (seen < kt) return null
            // Keep the counter small; only its value modulo kt and "at least kt" matter.
            if (seen == kt * 1024) seen = kt * 2
            for (f in 0 until bands) {
                val y = f * outChannels
                if (bias != null) bias.copyInto(out, y) else out.fill(0f, y, y + outChannels)
            }
            for (t in 0 until kt) {
                val x = rows[(seen + t) % kt] // oldest first
                for (df in 0 until kf) {
                    val shift = df - kf / 2
                    for (f in maxOf(0, -shift) until minOf(bands, bands - shift)) {
                        val from = (f + shift) * inChannels
                        val y = f * outChannels
                        for (c in 0 until inChannels) {
                            axpy(x[from + c], w, ((t * kf + df) * inChannels + c) * outChannels, out, y, outChannels)
                        }
                    }
                }
            }
            if (!last) activate(out)
            return out
        }
    }

    private class MaxPool(private val timeStride: Int, bands: Int, private val channels: Int) : Stage {
        private val outBands = bands / 2
        private val out = FloatArray(outBands * channels)
        private var pending = 0

        override fun reset() { pending = 0 }

        override fun push(row: FloatArray): FloatArray? {
            if (pending == 0) out.fill(Float.NEGATIVE_INFINITY)
            for (f in 0 until outBands * 2) {
                val y = (f / 2) * channels
                val x = f * channels
                for (c in 0 until channels) if (row[x + c] > out[y + c]) out[y + c] = row[x + c]
            }
            pending = (pending + 1) % timeStride
            return if (pending == 0) out else null
        }
    }

    private companion object {
        /** Time stride of the 2-band max-pool after each of the 20 convolutions, or null for none. */
        val POOL_AFTER: List<Int?> = listOf(
            null, null, 2,
            null, null, null, 1,
            null, null, null, 2,
            null, null, null, 1,
            null, null, null, 2,
            null,
        )

        fun axpy(a: Float, x: FloatArray, xo: Int, y: FloatArray, yo: Int, n: Int) {
            for (i in 0 until n) y[yo + i] += a * x[xo + i]
        }

        /** Leaky ReLU (0.2), floored at −0.4. */
        fun activate(x: FloatArray) {
            for (i in x.indices) if (x[i] < 0f) x[i] = max(x[i] * 0.2f, -0.4f)
        }
    }
}

/** The trained part: the last [steps] embeddings, normalised, through a small fully connected net. */
internal class WakeHead(weights: WakeWeights) {
    private val mean = weights["head.mean"].data
    private val scale = weights["head.scale"].data
    private val layers = generateSequence(0) { it + 1 }.takeWhile { weights.has("head$it.w") }
        .map { weights["head$it.w"] to weights["head$it.b"].data }.toList()
    private val size = mean.size
    private val steps = layers.first().first.dims[0] / size
    private val history = FloatArray(steps * size)
    private var filled = 0

    fun reset() { filled = 0 }

    /** The wake probability, or null until the window is full. */
    fun push(embedding: FloatArray): Float? {
        history.copyInto(history, 0, size, history.size)
        val at = history.size - size
        for (i in 0 until size) history[at + i] = (embedding[i] - mean[i]) * scale[i]
        if (filled < steps) filled++
        if (filled < steps) return null
        var x = history
        layers.forEachIndexed { n, (w, b) ->
            val out = b.copyOf()
            for (i in x.indices) {
                val a = x[i]
                if (a != 0f) for (o in out.indices) out[o] += a * w.data[i * out.size + o]
            }
            if (n < layers.lastIndex) for (o in out.indices) if (out[o] < 0f) out[o] = 0f
            x = out
        }
        return 1f / (1f + exp(-x[0]))
    }
}
