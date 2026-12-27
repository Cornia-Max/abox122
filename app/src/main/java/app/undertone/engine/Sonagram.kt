package app.undertone.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/** A spectrogram: [width] columns of [Sonagram.ROWS] strengths, row 0 being the lowest frequency. */
class Picture(val width: Int, val data: ByteArray)

/** Draws speech: one column every 16 ms, 0 to 4 kHz, fine enough to see the harmonics move with the melody. */
class Sonagram(private var peak: Float = -28f) {
    private val pending = FloatQueue().apply { add(FloatArray(WINDOW - HOP)) }
    private val re = FloatArray(N); private val im = FloatArray(N)

    fun push(x: FloatArray): ByteArray {
        pending.add(x)
        val n = ((pending.size - WINDOW) / HOP + 1).coerceAtLeast(0); val out = ByteArray(n * ROWS)
        for (c in 0 until n) { column(pending.peek(WINDOW), 0, out, c); pending.drop(HOP) }
        return out
    }

    /** Writes column [c] of [out] from the [WINDOW] samples at [from]; missing samples count as silence. */
    fun column(x: FloatArray, from: Int, out: ByteArray, c: Int) {
        re.fill(0f); im.fill(0f)
        var last = 0f
        for (i in 0 until WINDOW) { val v = x.getOrElse(from + i) { 0f }; re[i] = (v - .9f * last) * window[i]; last = v }
        fft(re, im)
        val db = FloatArray(ROWS); var top = -120f
        for (r in 0 until ROWS) {
            var e = 0f
            for (b in r * BINS / ROWS..(r + 1) * BINS / ROWS) e = max(e, re[b] * re[b] + im[b] * im[b])
            db[r] = 10 * log10(e / (WINDOW * WINDOW / 16f) + 1e-12f); top = max(top, db[r])
        }
        // Follows the loudest part of the voice, so quiet and loud speakers both fill the picture.
        peak = if (top > peak) peak + (top - peak) * .5f else max(-48f, peak - .02f)
        for (r in 0 until ROWS) { val v = ((db[r] - peak + RANGE) / RANGE).coerceIn(0f, 1f); out[c * ROWS + r] = (v * v * (3 - 2 * v) * 255).toInt().toByte() }
    }

    companion object {
        const val ROWS = 96; const val HOP = 256; const val WINDOW = 640
        private const val N = 1024; private const val BINS = 256; private const val RANGE = 42f
        private val window = FloatArray(WINDOW) { (.5 - .5 * cos(2 * PI * it / WINDOW)).toFloat() }
        private val cosines = FloatArray(N / 2) { cos(2 * PI * it / N).toFloat() }
        private val sines = FloatArray(N / 2) { -sin(2 * PI * it / N).toFloat() }

        private fun fft(re: FloatArray, im: FloatArray) {
            var j = 0
            for (i in 1 until N) { var bit = N shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j xor bit; if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b } }
            var len = 2
            while (len <= N) {
                val step = N / len
                for (i in 0 until N step len) for (k in 0 until len / 2) {
                    val c = cosines[k * step]; val s = sines[k * step]; val p = i + k; val q = p + len / 2
                    val a = re[q] * c - im[q] * s; val b = re[q] * s + im[q] * c
                    re[q] = re[p] - a; im[q] = im[p] - b; re[p] += a; im[p] += b
                }
                len = len shl 1
            }
        }

        fun of(x: FloatArray): Picture { val d = Sonagram().run { push(x.copyOf(4800)); push(x) }; return Picture(d.size / ROWS, d) }

        /** A whole recording squeezed into [width] columns. [read] returns samples from a position, so it need not be in memory. */
        fun overview(samples: Int, width: Int, read: (Int, Int) -> FloatArray): Picture {
            val s = Sonagram(); val d = ByteArray(width * ROWS)
            for (c in 0 until width) s.column(read((c * samples.toLong() / width).toInt(), WINDOW), 0, d, c)
            return Picture(width, d)
        }
    }
}

/** The last few seconds of a live conversion: what went in and what came out, column by column at the moment it happened. */
class Scope {
    val lanes = arrayOf(ByteArray(WIDTH * Sonagram.ROWS), ByteArray(WIDTH * Sonagram.ROWS))
    /** Columns written since the start. Column n lives at n % WIDTH. Written last, so a reader never sees half a column. */
    @Volatile var written = 0L; private set
    private var heard = Sonagram(); private var made = Sonagram()

    fun push(input: FloatArray, output: FloatArray) {
        val a = heard.push(input); val b = made.push(output); val n = a.size / Sonagram.ROWS; val late = a.size - b.size
        for (c in 0 until n) {
            val at = ((written + c) % WIDTH).toInt() * Sonagram.ROWS; val from = c * Sonagram.ROWS
            a.copyInto(lanes[0], at, from, from + Sonagram.ROWS)
            if (from >= late) b.copyInto(lanes[1], at, from - late, from - late + Sonagram.ROWS) else lanes[1].fill(0, at, at + Sonagram.ROWS)
        }
        written += n
    }
    fun clear() { lanes.forEach { it.fill(0) }; written = 0; heard = Sonagram(); made = Sonagram() }
    companion object { const val WIDTH = 320 }
}
