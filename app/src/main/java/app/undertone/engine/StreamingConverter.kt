package app.undertone.engine

import ai.onnxruntime.OnnxTensor
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a stream of 16 kHz speech into the same words in another voice.
 *
 * Every 160 ms: log-mel features -> speech encoder (what is said, not who says it) -> flow decoder (draws the target
 * voice's spectrum) -> vocoder (waveform). State is carried between chunks, so speech is continuous. Output sample n
 * lines up with input sample n; it becomes available about 300 ms later.
 */
class StreamingConverter(private val m: VoiceModels, @Volatile var timbre: Timbre, steps: Int = 2, private val gaussian: () -> Float = gaussianSource()) {
    /** How many times each piece is refined: more sounds better and takes longer. May change while it runs. */
    @Volatile var steps = steps
    private fun times() = when (steps) { 1 -> floatArrayOf(1f, 0f); 2 -> floatArrayOf(1f, .8f, 0f); else -> floatArrayOf(1f, .667f, .333f, 0f) }

    private val pcm = FloatQueue(16_384)
    private val features = FloatQueue(80 * 64)
    private val content = FloatQueue(256 * 64)
    private val mel = FloatQueue(80 * 128)

    private var attention = FloatArray(6 * 4 * 8 * 128)
    private var conv = FloatArray(6 * 256 * 8)
    private var encoderPos = 8L
    private var lastContent: FloatArray? = null

    private var cache = Array(8) { FloatArray(0) }
    private var decoderPos = 0L
    private val overlapNoise = FloatArray(4 * 80) { gaussian() }

    private var melBase = 0
    private var emitted = 0
    private var tail: FloatArray? = null

    fun push(x: FloatArray): FloatArray {
        pcm.add(x)
        extractFeatures()
        while (features.size >= 19 * 80) {
            encode()
            while (content.size >= 16 * 256) decode()
        }
        return vocode()
    }

    private fun extractFeatures() {
        val n = if (pcm.size < 400) 0 else (pcm.size - 400) / 160 + 1
        if (n == 0) return
        val src = pcm.peek((n - 1) * 160 + 400)
        val frames = FloatArray(n * 400)
        for (i in 0 until n) for (j in 0 until 400) frames[i * 400 + j] = src[i * 160 + j] * 32768f
        m.tensor(frames, n.toLong(), 400).use { t -> m.fbank.run(mapOf("frames" to t)).use { features.add(m.floats(it, 0)) } }
        pcm.drop(n * 160)
    }

    private fun encode() {
        if (encoderPos + 4 > 4980) encoderPos = 16 // the position table ends at 5000; caches stay valid across the wrap
        val inputs = mapOf(
            "xs" to m.tensor(features.peek(19 * 80), 1, 19, 80), "offset" to m.scalar(encoderPos), "required_cache_size" to m.scalar(8),
            "att_cache" to m.tensor(attention, 6, 4, 8, 128), "cnn_cache" to m.tensor(conv, 6, 1, 256, 8),
        )
        val bn = try { m.asr.run(inputs).use { attention = m.floats(it, 1); conv = m.floats(it, 2); m.floats(it, 0) } } finally { inputs.values.forEach(OnnxTensor::close) }
        encoderPos += 4
        features.drop(16 * 80)

        // 4 content frames (40 ms) -> 16 (10 ms), interpolated from the previous chunk's last frame.
        val previous = lastContent ?: bn.copyOf(256)
        val up = FloatArray(16 * 256)
        for (f in 1..16) {
            val a = (f - 1) / 4; val w = (f - a * 4) / 4f
            for (d in 0 until 256) {
                val lo = if (a == 0) previous[d] else bn[(a - 1) * 256 + d]
                up[(f - 1) * 256 + d] = lo + (bn[a * 256 + d] - lo) * w
            }
        }
        lastContent = bn.copyOfRange(3 * 256, 4 * 256)
        content.add(up)
    }

    private fun decode() {
        val voice = timbre; val times = times()
        val x = FloatArray(16 * 80)
        overlapNoise.copyInto(x)
        for (i in 4 * 80 until x.size) x[i] = gaussian()
        x.copyInto(overlapNoise, 0, 12 * 80)

        val fixed = HashMap<String, OnnxTensor>()
        fixed["cond"] = m.tensor(content.peek(16 * 256), 1, 16, 256)
        fixed["spks"] = m.tensor(voice.embedding, 1, 256)
        fixed["k_mem"] = m.tensor(voice.keys, 1, 32, 256)
        fixed["v_mem"] = m.tensor(voice.values, 1, 32, 256)
        fixed["offset"] = m.scalar(decoderPos)
        for (l in 0 until 4) {
            fixed["k_cache$l"] = memory(cache[2 * l])
            fixed["v_cache$l"] = memory(cache[2 * l + 1])
        }
        try {
            for (s in 0 until times.size - 1) {
                val t = times[s]; val r = times[s + 1]
                val step = mapOf("x" to m.tensor(x, 1, 16, 80), "t" to m.tensor(floatArrayOf(t), 1), "r" to m.tensor(floatArrayOf(r), 1))
                try {
                    m.dit.run(fixed + step).use { out ->
                        val u = m.floats(out, 0)
                        for (i in x.indices) x[i] -= (t - r) * u[i]
                        if (s == times.size - 2) cache = Array(8) { m.floats(out, it + 1) }
                    }
                } finally { step.values.forEach(OnnxTensor::close) }
            }
        } finally { fixed.values.forEach(OnnxTensor::close) }
        decoderPos += 12
        content.drop(12 * 256)
        mel.add(FloatArray(12 * 80) { (x[it] + 1f) / 2f })
    }

    /** Layers remember different spans (up to 36 frames); the graph trims them, so the length comes from the data. */
    private fun memory(c: FloatArray) = m.tensor(c, 1, 2, c.size / 128L, 64)

    private fun vocode(): FloatArray {
        val end = melBase + mel.size / 80 - 1 - LOOKAHEAD
        if (end - emitted < 8) return FloatArray(0)
        val from = max(melBase, emitted - LEFT_CONTEXT)
        val frames = melBase + mel.size / 80 - from
        val rows = mel.peek(frames * 80, (from - melBase) * 80)
        val cols = FloatArray(frames * 80)
        for (f in 0 until frames) for (b in 0 until 80) cols[b * frames + f] = rows[f * 80 + b]
        val wav = m.tensor(cols, 1, 80, frames.toLong()).use { t -> m.vocoder.run(mapOf("mel" to t)).use { m.floats(it, 0) } }

        val start = (emitted - from) * 160; val n = (end - emitted) * 160
        val out = wav.copyOfRange(start, start + n)
        tail?.let { old -> // cross-fade over the part the previous chunk had already predicted
            for (i in 0 until min(old.size, n)) { val g = (.5 - .5 * cos(PI * (i + .5) / old.size)).toFloat(); out[i] = out[i] * g + old[i] * (1 - g) }
        }
        tail = wav.copyOfRange(start + n, min(wav.size, start + n + 320))
        emitted = end
        val drop = max(0, emitted - LEFT_CONTEXT - melBase)
        mel.drop(drop * 80); melBase += drop
        return out
    }

    private companion object { const val LOOKAHEAD = 3; const val LEFT_CONTEXT = 24 }
}

fun gaussianSource(seed: Long = System.nanoTime()): () -> Float { val r = Random(seed); return { r.nextGaussian().toFloat() } }
