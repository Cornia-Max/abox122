package app.undertone.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

private fun log2(v: Float) = ln(v) / ln(2f)

/** Streaming pitch tracker: one value per 10 ms, 0 where there is no trustworthy pitch. */
class PitchTracker {
    private val q = FloatQueue()
    private var peak = .02f
    private var last = 0f; private var gap = 99
    private val history = FloatArray(400); private var seen = 0
    val voicedFrames get() = seen
    /** Median of the last ~4 s of voiced speech: the speaker's resting pitch. */
    fun median(): Float { val n = min(seen, history.size); return if (n == 0) 0f else history.copyOf(n).also { it.sort() }[n / 2] }

    fun push(x: FloatArray): FloatArray {
        q.add(x)
        val n = max(0, (q.size - NEED) / HOP + if (q.size >= NEED) 1 else 0)
        if (n == 0) return FloatArray(0)
        val s = q.peek((n - 1) * HOP + NEED)
        val out = FloatArray(n) { clean(frame(s, it * HOP)) }
        q.drop(n * HOP)
        return out
    }

    private val corr = FloatArray(HI)
    private fun frame(s: FloatArray, at: Int): Float {
        var aa = 0f; for (i in 0 until W) aa += s[at + i] * s[at + i]
        val level = sqrt(aa / W); peak = max(level, peak * .9995f)
        if (level < max(.002f, .12f * peak)) return 0f
        var ee = 0f; for (i in 0 until W) ee += s[at + LO + i] * s[at + LO + i]
        var best = 0f
        for (l in LO until HI) {
            var c = 0f; for (i in 0 until W) c += s[at + i] * s[at + i + l]
            corr[l] = c / sqrt(aa * ee + 1e-9f); best = max(best, corr[l])
            ee += s[at + l + W] * s[at + l + W] - s[at + l] * s[at + l]
        }
        if (best < .55f) return 0f
        var pick = -1; var dist = 9f
        for (l in LO + 1 until HI - 1) if (corr[l] >= .86f * best && corr[l] >= corr[l - 1] && corr[l] >= corr[l + 1]) {
            if (last == 0f || gap > 6) { pick = l; break }
            val e = abs(log2(SAMPLE_RATE / l / last)); if (e < dist) { dist = e; pick = l }
        }
        if (pick < 0) return 0f
        val a = corr[pick - 1]; val b = corr[pick]; val c = corr[pick + 1]
        return SAMPLE_RATE / (pick + ((a - c) / (2 * (a - 2 * b + c) - 1e-9f)).coerceIn(-.5f, .5f))
    }

    /** Rejects octave slips and sudden jumps that no voice makes. */
    private fun clean(f: Float): Float {
        gap++
        if (f == 0f) return 0f
        val m = median()
        if (seen > 25 && (f > m * 1.75f || f < m * .57f)) return 0f
        if (last > 0f && gap <= 3 && abs(log2(f / last)) > .18f) return 0f
        last = f; gap = 0; history[seen++ % history.size] = f
        if (seen > 1_000_000) seen = history.size
        return f
    }

    companion object { const val HOP = 160; const val W = 400; val LO = SAMPLE_RATE / 480; val HI = SAMPLE_RATE / 65; val NEED = W + HI + 1 }
}

/**
 * Experimental: carries the speaker's own intonation onto the converted voice.
 *
 * The converter draws a plausible pitch line for the target voice, which keeps about three quarters of how you said it.
 * This compares both pitch lines, each against its own speaker's resting pitch, and bends the output to follow yours.
 * Pitch is moved pitch-synchronously (TD-PSOLA), so the voice's formants, and with them its identity, stay put.
 * Unvoiced sounds pass through untouched.
 */
class MelodyTransfer {
    @Volatile var amount = 0f
    @Volatile var semitones = 0f
    private val source = PitchTracker(); private val output = PitchTracker()
    private val sourceF0 = FloatQueue(); private var sourceBase = 0
    private var y = FloatArray(1 shl 17); private var base = 0; private var end = 0       // converted audio, absolute positions
    private var wet = FloatArray(1 shl 17); private var norm = FloatArray(1 shl 17)
    private val f0 = FloatQueue(); private val ratio = FloatQueue(); private var frames = 0; private var frameBase = 0
    private val recent = FloatArray(2 * AHEAD + 1) { Float.NaN }
    private var bend = 0f; private var agree = 1f
    private var mark = 0.0; private var synth = 0.0; private var voiced = false; private var emitted = 0; private var mix = 0f

    fun input(x: FloatArray) = sourceF0.add(source.push(x))

    fun output(x: FloatArray): FloatArray {
        if (end + x.size - base > y.size) compact()
        System.arraycopy(x, 0, y, end - base, x.size); end += x.size
        for (f in output.push(x)) analyse(f)
        synthesise()
        return emit()
    }

    private fun analyse(f: Float) {
        val i = frames++ - sourceBase
        val s = if (i in 0 until sourceF0.size) sourceF0.peek(1, i)[0] else 0f
        var d = Float.NaN
        if (s > 0 && f > 0 && source.voicedFrames > 20 && output.voicedFrames > 20) {
            d = log2(s / source.median()) - log2(f / output.median())
            // When the two lines disagree wildly the tracking is not to be trusted: back off instead of bending.
            agree += ((if (abs(d) < .5f) 1f else 0f) - agree) * .03f
            if (abs(d) >= .5f) d = Float.NaN
        }
        f0.add(floatArrayOf(f))
        System.arraycopy(recent, 1, recent, 0, recent.size - 1); recent[recent.size - 1] = d
        if (frames <= AHEAD) return
        // Centred smoothing (20 ms look-ahead), so the bend is not late.
        var sum = 0f; var weight = 0f
        for (k in recent.indices) if (!recent[k].isNaN()) { val w = (AHEAD + 1 - abs(k - AHEAD)).toFloat(); sum += recent[k] * w; weight += w }
        if (weight > 0) bend = sum / weight else bend *= .985f
        val trust = ((agree - .55f) / .25f).coerceIn(0f, 1f)
        ratio.add(floatArrayOf(2f.pow((bend * amount * trust).coerceIn(-.42f, .42f) + semitones / 12f)))
        if (sourceF0.size > 2000 && i > 1000) { sourceF0.drop(1000); sourceBase += 1000 }
        if (ratio.size > 2000) { f0.drop(1000); ratio.drop(1000); frameBase += 1000 }
    }

    // A tracker frame looks at NEED samples; its pitch belongs to the middle of them.
    private fun at(q: FloatQueue, t: Double): Float { val i = ((t - PitchTracker.W * .7) / PitchTracker.HOP).toInt() - frameBase; return if (q.size == 0) 0f else q.peek(1, i.coerceIn(0, q.size - 1))[0] }

    private fun synthesise() {
        val limit = min(end - 260, (frames - AHEAD) * PitchTracker.HOP + 280)
        while (mark < limit) {
            val f = at(f0, mark)
            if (f <= 0f) { voiced = false; mark += 40; continue }
            val t = SAMPLE_RATE / f.toDouble()
            // Snap to the local peak so grains are cut at the same point of every glottal cycle.
            val r = (t * .3).toInt(); var m = mark.toInt(); var top = -9f
            for (i in max(base, mark.toInt() - r)..mark.toInt() + r) if (y[i - base] > top) { top = y[i - base]; m = i }
            if (!voiced) { synth = m.toDouble(); voiced = true }
            val step = t / at(ratio, m.toDouble())
            while (synth <= m + t / 2) { grain(m, synth.toInt(), t.toInt()); synth += step }
            mark = m + t
        }
    }

    private fun grain(from: Int, to: Int, t: Int) {
        for (i in -t..t) {
            val s = from + i - base; val d = to + i - base
            if (s < 0 || s >= end - base || d < 0 || d >= wet.size) continue
            val w = (.5 + .5 * cos(PI * i / (t + 1))).toFloat()
            wet[d] += y[s] * w; norm[d] += w
        }
    }

    private fun emit(): FloatArray {
        val until = min(mark.toInt(), end) - 250
        if (until <= emitted) return FloatArray(0)
        val active = amount > .01f || abs(semitones) > .05f
        val out = FloatArray(until - emitted) { k ->
            val p = emitted + k - base
            val target = if (active && norm[p] > .5f) 1f else 0f
            mix += (target - mix).coerceIn(-.0125f, .0125f) // 5 ms cross-fade between untouched and bent audio
            if (mix <= 0f) y[p] else y[p] * (1 - mix) + (if (norm[p] > .3f) wet[p] / max(norm[p], .6f) else y[p]) * mix
        }
        emitted = until
        return out
    }

    private fun compact() {
        val keep = emitted - 1000 - base
        if (keep <= 0) return
        for (a in arrayOf(y, wet, norm)) { System.arraycopy(a, keep, a, 0, a.size - keep); a.fill(0f, a.size - keep, a.size) }
        base += keep
    }

    private companion object { const val AHEAD = 2 }
}
