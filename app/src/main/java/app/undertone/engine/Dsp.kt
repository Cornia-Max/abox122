package app.undertone.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

fun rms(x: FloatArray, from: Int = 0, count: Int = x.size - from): Float {
    if (count <= 0) return 0f
    var s = 0.0
    for (i in from until from + count) s += x[i] * x[i].toDouble()
    return sqrt(s / count).toFloat()
}

/** Windowed-sinc resampler for streams of any rate. */
class Resampler(private val from: Int, private val to: Int) {
    private val ratio = from.toDouble() / to
    private val cutoff = min(1.0, to.toDouble() / from) * .94
    private val half = (16 / cutoff).toInt() + 1
    private val phases = 256
    private val table = Array(phases + 1) { p ->
        FloatArray(2 * half) { k ->
            val t = (k - half + 1) - p.toDouble() / phases
            val s = if (abs(t) < 1e-9) cutoff else sin(PI * cutoff * t) / (PI * t)
            (s * (.5 + .5 * cos(PI * t / half))).toFloat()
        }
    }
    private val q = FloatQueue().apply { add(FloatArray(half - 1)) }
    private var pos = 0.0

    fun push(x: FloatArray): FloatArray {
        if (from == to) return x
        q.add(x)
        val out = FloatArray(((q.size - 2 * half - pos) / ratio).toInt().coerceAtLeast(0) + 1)
        var n = 0
        val src = q.peek(q.size)
        while (pos.toInt() + 2 * half <= src.size && n < out.size) {
            val i = pos.toInt(); val c = table[((pos - i) * phases + .5).toInt()]
            var s = 0f
            for (k in c.indices) s += src[i + k] * c[k]
            out[n++] = s; pos += ratio
        }
        val used = min(pos.toInt(), q.size); q.drop(used); pos -= used
        return out.copyOf(n)
    }
}

/**
 * Keeps the performance human. The converter normalises loudness, so this puts the speaker's own dynamics back
 * (whispers stay quiet, shouts stay loud) and mutes the gaps between phrases. Because output arrives ~300 ms after
 * input, the gate can see speech coming and never clips the first syllable.
 */
class SpeechShaper {
    @Volatile var expression = .5f
    @Volatile var gate = true
    private val level = FloatArray(1024)   // input level per 10 ms block, ring
    private var inBlocks = 0L; private var outBlocks = 0L
    private val pendingIn = FloatQueue(); private val pendingOut = FloatQueue()
    private var floor = .002f; private var inLong = .05f; private var outLong = .1f; private var outNow = .05f; private var inNow = .05f
    private var gain = 1f; private var open = 0f

    fun input(x: FloatArray) {
        pendingIn.add(x)
        while (pendingIn.size >= BLOCK) {
            val r = rms(pendingIn.take(BLOCK))
            floor = if (r < floor) max(1e-4f, floor * .9f + r * .1f) else min(.03f, floor * 1.0015f)
            level[(inBlocks++ % level.size).toInt()] = r
        }
    }
    private fun speech(r: Float) = r > max(floor * 3f, .0035f)

    fun output(x: FloatArray): FloatArray {
        pendingOut.add(x)
        val n = pendingOut.size / BLOCK
        val out = pendingOut.take(n * BLOCK)
        for (b in 0 until n) {
            var near = false
            for (k in outBlocks - 18..outBlocks + 8) if (k in 0 until inBlocks && k > inBlocks - level.size) near = near || speech(level[(k % level.size).toInt()])
            val lin = level[(min(outBlocks, max(0L, inBlocks - 1)) % level.size).toInt()]
            val lout = rms(out, b * BLOCK, BLOCK)
            if (speech(lin)) {
                inNow += (lin - inNow) * .12f; outNow += (lout - outNow) * .12f
                inLong += (inNow - inLong) * .004f; outLong += (outNow - outLong) * .004f
            }
            val wanted = ((inNow / max(1e-4f, inLong)) / max(.05f, outNow / max(1e-4f, outLong))).pow(expression).coerceIn(.3f, 2.2f)
            val g0 = gain * open
            gain += (wanted - gain) * .15f
            open += ((if (near || !gate) 1f else 0f) - open).coerceIn(-.08f, .34f)
            val g1 = gain * open
            for (i in 0 until BLOCK) out[b * BLOCK + i] = soft(out[b * BLOCK + i] * (g0 + (g1 - g0) * i / BLOCK))
            outBlocks++
        }
        return out
    }
    private fun soft(v: Float) = if (abs(v) < .8f) v else (if (v > 0) 1 else -1) * (.8f + .2f * ((abs(v) - .8f) / .2f).let { it / (1 + it) })
    private companion object { const val BLOCK = 160 }
}

/** Median pitch of the voiced parts, or null when there is no clear pitch. */
fun medianPitch(x: FloatArray): Float? {
    val w = 640; val lo = SAMPLE_RATE / 420; val hi = SAMPLE_RATE / 65
    val starts = (0 until x.size - w - hi step 960).toList()
    if (starts.isEmpty()) return null
    val loud = starts.map { rms(x, it, w) }; val limit = max(1e-3f, loud.sorted()[(loud.size * .9f).toInt().coerceAtMost(loud.size - 1)] * .35f)
    val found = ArrayList<Float>()
    val n = FloatArray(hi)
    for ((k, s) in starts.withIndex()) {
        if (loud[k] < limit) continue
        var aa = 1e-9; for (i in 0 until w step 2) aa += x[s + i] * x[s + i].toDouble()
        var best = 0f
        for (l in lo until hi) {
            var c = 0.0; var e = 1e-9
            for (i in 0 until w step 2) { val v = x[s + i + l]; c += x[s + i] * v; e += v * v.toDouble() }
            n[l] = (c / sqrt(aa * e)).toFloat(); best = max(best, n[l])
        }
        if (best < .6f) continue
        for (l in lo + 1 until hi - 1) if (n[l] >= .88f * best && n[l] >= n[l - 1] && n[l] >= n[l + 1]) { found += SAMPLE_RATE / l.toFloat(); break }
    }
    return if (found.size < 3) null else found.sorted()[found.size / 2]
}
