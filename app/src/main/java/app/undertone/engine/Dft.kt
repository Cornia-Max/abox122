package app.undertone.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The spectrum of [n] complex samples, for any [n] (Bluestein's method). Not safe to share between threads. */
class Dft(val n: Int) {
    private val m = Integer.highestOneBit(2 * n - 1).let { if (it == 2 * n - 1) it else it * 2 }
    private val tc = FloatArray(m / 2) { cos(2 * PI * it / m).toFloat() }; private val ts = FloatArray(m / 2) { -sin(2 * PI * it / m).toFloat() }
    private val wc = FloatArray(n) { cos(PI * (it.toLong() * it % (2 * n)) / n).toFloat() }; private val ws = FloatArray(n) { -sin(PI * (it.toLong() * it % (2 * n)) / n).toFloat() }
    private val kr = FloatArray(m); private val ki = FloatArray(m); private val a = FloatArray(m); private val b = FloatArray(m)
    init { for (i in 0 until n) { kr[i] = wc[i]; ki[i] = -ws[i]; if (i > 0) { kr[m - i] = wc[i]; ki[m - i] = -ws[i] } }; fft(kr, ki) }

    fun forward(re: FloatArray, im: FloatArray) {
        a.fill(0f); b.fill(0f); for (i in 0 until n) { a[i] = re[i] * wc[i] - im[i] * ws[i]; b[i] = re[i] * ws[i] + im[i] * wc[i] }
        fft(a, b); for (i in 0 until m) { val r = a[i] * kr[i] - b[i] * ki[i]; b[i] = a[i] * ki[i] + b[i] * kr[i]; a[i] = r }
        fft(b, a) // swapping the two parts runs it backwards
        for (i in 0 until n) { val r = a[i] / m; val j = b[i] / m; re[i] = r * wc[i] - j * ws[i]; im[i] = r * ws[i] + j * wc[i] }
    }
    fun inverse(re: FloatArray, im: FloatArray) { forward(im, re); for (i in 0 until n) { re[i] /= n; im[i] /= n } }

    private fun fft(re: FloatArray, im: FloatArray) {
        var j = 0
        for (i in 1 until m) { var bit = m shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j xor bit; if (i < j) { val x = re[i]; re[i] = re[j]; re[j] = x; val y = im[i]; im[i] = im[j]; im[j] = y } }
        var len = 2
        while (len <= m) {
            val step = m / len; val half = len / 2
            for (i in 0 until m step len) for (k in 0 until half) {
                val c = tc[k * step]; val s = ts[k * step]; val p = i + k; val q = p + half; val x = re[q] * c - im[q] * s; val y = re[q] * s + im[q] * c
                re[q] = re[p] - x; im[q] = im[p] - y; re[p] += x; im[p] += y
            }
            len = len shl 1
        }
    }
}
