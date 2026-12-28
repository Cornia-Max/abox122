package app.undertone.clone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.undertone.engine.Dft
import app.undertone.media.PcmFile
import app.undertone.media.toPcm16
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Takes the music out from behind a voice, with the vocal network of Deezer's Spleeter. The network expects 44.1 kHz
 * spectra; ours are taken straight from 16 kHz sound with a window of the same length in time, which fills the lower
 * three quarters of its input and leaves the rest empty.
 */
class Separator(file: File, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { it.setIntraOpNumThreads(threads); it.setCPUArenaAllocator(false); it.setMemoryPatternOptimization(false); env.createSession(file.path, it) }
    private val dft = Dft(N)

    /** The voice in up to [STEP] samples of [clip] from [from]. The sound around them is taken into account. */
    fun voice(clip: PcmFile, from: Int): FloatArray {
        val lead = N - HOP; val x = FloatArray(HOP * (FRAMES - 1) + N); val first = maxOf(0, from - lead); clip.read(first, from - lead + x.size - first).copyInto(x, first - (from - lead))
        val re = Array(FRAMES) { FloatArray(N) }; val strengths = FloatArray(2 * FRAMES * BINS)
        // Two frames share one transform: the first as the real part, the second as the imaginary part.
        for (f in 0 until FRAMES step 2) {
            val a = re[f]; val b = re[f + 1]; for (i in 0 until N) { a[i] = x[f * HOP + i] * window[i]; b[i] = x[(f + 1) * HOP + i] * window[i] }
            dft.forward(a, b)
            for (k in 0..N / 2) {
                val m = (N - k) % N; val ar = (a[k] + a[m]) / 2; val ai = (b[k] - b[m]) / 2; val br = (b[k] + b[m]) / 2; val bi = (a[m] - a[k]) / 2
                strengths[f * BINS + k] = sqrt(ar * ar + ai * ai) * SCALE; strengths[(f + 1) * BINS + k] = sqrt(br * br + bi * bi) * SCALE
            }
        }
        strengths.copyInto(strengths, FRAMES * BINS, 0, FRAMES * BINS) // the network wants a left and a right side
        val vocal = OnnxTensor.createTensor(env, FloatBuffer.wrap(strengths), longArrayOf(2, 1, FRAMES.toLong(), BINS.toLong())).use { t -> session.run(mapOf("x" to t)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(FRAMES * BINS).also { b.get(it) } } } }
        val y = FloatArray(x.size)
        for (f in 0 until FRAMES step 2) {
            val a = re[f]; val b = re[f + 1]; fun keep(g: Int, k: Int) = (vocal[g * BINS + k] / (strengths[g * BINS + k] + 1e-6f)).coerceIn(0f, 1f)
            for (k in 0..N / 2) {
                val m = (N - k) % N; val p = keep(f, k); val q = keep(f + 1, k)
                val ar = (a[k] + a[m]) / 2 * p; val ai = (b[k] - b[m]) / 2 * p; val br = (b[k] + b[m]) / 2 * q; val bi = (a[m] - a[k]) / 2 * q
                a[k] = ar - bi; b[k] = ai + br; a[m] = ar + bi; b[m] = br - ai
            }
            dft.inverse(a, b); for (i in 0 until N) { y[f * HOP + i] += a[i] * window[i] / 1.5f; y[(f + 1) * HOP + i] += b[i] * window[i] / 1.5f }
        }
        return y.copyOfRange(lead, lead + minOf(STEP, clip.samples - from))
    }

    /** Listens in on a few places. Below [MUSIC] there's enough going on behind the voice to take it out. */
    fun hasMusic(clip: PcmFile, progress: (Float) -> Unit): Boolean {
        val spots = minOf(6, (clip.samples + STEP - 1) / STEP); var with = 0; var heard = 0
        for (i in 0 until spots) {
            val at = ((clip.samples - STEP).coerceAtLeast(0) * (if (spots == 1) .5 else i / (spots - 1.0))).toInt(); val v = voice(clip, at); val x = clip.read(at, v.size); progress((i + 1f) / spots)
            var a = 1e-9; var b = 1e-9; for (k in v.indices) { a += v[k] * v[k].toDouble(); b += (x[k] - v[k]).toDouble().let { it * it } }
            if ((a + b) / v.size > 1e-6) { heard++; if (10 * log10(a / b) < MUSIC) with++ }
        }
        return with * 4 >= heard && with > 0
    }

    /** Writes the voice in [clip] to [to], going on from what is already there. */
    fun clean(clip: PcmFile, to: File, progress: (Float) -> Unit) {
        val done = PcmFile(to); FileOutputStream(to, true).use { o ->
            o.channel.truncate(done.samples / STEP * STEP * 2L); var at = done.samples / STEP * STEP
            while (at < clip.samples) { progress(at / clip.samples.toFloat()); val v = voice(clip, at); o.write(toPcm16(v)); at += v.size }
        }
    }
    override fun close() = session.close()

    companion object {
        private const val N = 1488; private const val HOP = N / 4; private const val FRAMES = 512; private const val BINS = 1024; private const val SCALE = 4096f / N
        /** Samples done at a time, about 12 seconds. */
        const val STEP = (FRAMES - 3) * HOP
        /** In dB. Clean speech measured 18 to 36, music 10 dB quieter than the voice 11 to 12. */
        const val MUSIC = 15.0
        private val window = FloatArray(N) { (.5 - .5 * cos(2 * PI * it / N)).toFloat() }
        fun file(dir: File) = ModelFile(dir, "https://huggingface.co/csukuangfj/sherpa-onnx-spleeter-2stems-int8/resolve/f315b4e699f7eab644977c7e69988733d877f6ee/vocals.int8.onnx", 26_238_864, sums = SUMS.split(" "), name = "separator/vocals.int8.onnx")
        private const val SUMS = "2697bc714281f25553790b725ca7e1ad9b322abe575cab2c34670937eb57c188 51f4c17693a40245d538bcdb9fd33e67240de8bb6e2603715c9f2c19d8477c9e"
    }
}

/** What a voice is learned from: the clip as it is, and the voice alone when there was music behind it. */
class Clip(private val whole: PcmFile, private val voice: PcmFile?) {
    val samples get() = whole.samples; val seconds get() = whole.seconds
    /** Without the music, to find out when the person can be heard. */
    fun clear(from: Int, count: Int) = (voice ?: whole).read(from, count)
    /** With the music turned down by 15 dB. Removing it completely takes a little of the voice along, which made clones less alike. */
    fun gentle(from: Int, count: Int): FloatArray { val x = whole.read(from, count); if (voice != null) { val v = voice.read(from, count); for (i in x.indices) x[i] = v[i] + .18f * (x[i] - v[i]) }; return x }
    /** How far the voice stands out in the clip as it was given, in dB. */
    fun contrast(from: Int, count: Int) = VoiceCloner.rate(whole.read(from, count))?.first ?: 0f
}
