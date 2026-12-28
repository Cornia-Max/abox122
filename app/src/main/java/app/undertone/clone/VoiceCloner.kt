package app.undertone.clone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.undertone.data.cosine
import app.undertone.engine.EMBEDDING
import app.undertone.engine.SAMPLE_RATE
import app.undertone.engine.rms
import app.undertone.media.PcmFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import kotlin.math.log10
import kotlin.math.max

class Learned(val embedding: FloatArray, val usedSeconds: Int, val totalSeconds: Int, val snr: Float, val consistency: Float, val droppedOthers: Boolean) {
    /** 0..3, from how much clean, consistent speech there was. */
    val grade get() = (if (usedSeconds >= 24) 1 else 0) + (if (snr >= 25) 1 else 0) + (if (consistency >= .75f) 1 else 0)
}

class CloneException(message: String) : IOException(message)

/** One scored stretch of a long recording. */
class Stretch(val start: Int, val snr: Float, val score: Float)

/** The voiceprints made so far, by where in the clip they start. Written to [file] one by one, so stopping halfway loses none. */
class Prints(private val file: File?) {
    private val all = HashMap<Int, FloatArray>()
    init {
        if (file?.exists() == true) {
            val row = 4L + 4 * EMBEDDING; val rows = (file.length() / row).toInt()
            DataInputStream(file.inputStream().buffered()).use { i -> repeat(rows) { all[i.readInt()] = FloatArray(EMBEDDING) { i.readFloat() } } }
            RandomAccessFile(file, "rw").use { it.setLength(rows * row) } // the last one may have been cut short
        }
    }
    operator fun get(start: Int) = all[start]
    operator fun set(start: Int, x: FloatArray) { all[start] = x; if (file != null) DataOutputStream(FileOutputStream(file, true).buffered()).use { o -> o.writeInt(start); x.forEach(o::writeFloat) } }
}

object VoiceCloner {
    const val WINDOW = 8 * SAMPLE_RATE
    private const val PARTS = 20
    private const val BEST = 10

    /** Rates every 8 s of the recording for speech, noise and clipping. Runs in one pass over the file. */
    private fun rate(pcm: Clip, progress: (Float) -> Unit): List<Stretch> {
        val out = ArrayList<Stretch>(); var at = 0
        while (at + 3 * SAMPLE_RATE <= pcm.samples) {
            rate(pcm.clear(at, WINDOW))?.let { (_, score) -> out += Stretch(at, pcm.contrast(at, WINDOW), score) }
            at += WINDOW; progress(at / pcm.samples.toFloat())
        }
        return out
    }
    fun rate(x: FloatArray): Pair<Float, Float>? {
        val f = FloatArray(x.size / 320) { rms(x, it * 320, 320) }; val s = f.sortedArray()
        val quiet = max(1e-5f, s[(s.size * .08f).toInt()]); val loud = s[(s.size * .9f).toInt()]
        if (loud < .004f) return null
        val snr = 20 * log10(loud / quiet)
        val speech = f.count { it > max(quiet * 2.5f, loud * .12f) } / f.size.toFloat()
        val clipped = x.count { it > .985f || it < -.985f } / x.size.toFloat()
        // Steady sound (music, hum) has little contrast between loud and quiet; speech has a lot.
        if (snr < 8 || speech < .3f) return null
        return snr to snr.coerceAtMost(45f) + 25 * speech.coerceAtMost(.85f) - 2500 * clipped.coerceAtMost(.02f)
    }

    /** Whether it's worth starting at all. */
    fun check(pcm: PcmFile) {
        if (pcm.seconds < 5) throw CloneException("That's too short. Use at least 10 seconds of speech; 30 seconds or more is best.")
        if ((0 until pcm.seconds).none { rms(pcm.read(it * SAMPLE_RATE, SAMPLE_RATE)) > .003f }) throw CloneException("There's nothing to hear in this clip. Check the microphone, or choose another file.")
    }

    /** The moments worth learning from. Quick, and says no to a clip that can't work before anything big is started. */
    fun choose(pcm: Clip, stage: (Stage, Float) -> Unit): List<Stretch> {
        stage(Stage.Choosing, 0f)
        val good = rate(pcm) { stage(Stage.Choosing, it) }
        if (good.isEmpty()) throw CloneException("No clear voice found in this clip. Use one where a person can be heard well for at least 10 seconds.")
        // Sample the whole recording evenly, taking the cleanest moment of each part. Picking only the cleanest overall
        // would learn whoever had the best microphone instead of whoever the recording is about.
        val parts = minOf(PARTS, good.size)
        return (0 until parts).map { k -> good.subList(k * good.size / parts, (k + 1) * good.size / parts).maxBy { it.score } }
    }

    fun learn(pcm: Clip, tried: List<Stretch>, encoder: File, threads: Int, made: Prints = Prints(null), stage: (Stage, Float) -> Unit): Learned {
        var loaded: SpeakerEncoder? = null
        val prints = try {
            tried.mapIndexed { i, w -> stage(Stage.Learning, i / tried.size.toFloat()); made[w.start] ?: (loaded ?: SpeakerEncoder(encoder, threads).also { loaded = it }).embed(pcm.gentle(w.start, WINDOW)).also { made[w.start] = it } }
        } finally { loaded?.close() }
        // Everyone who speaks forms a group of similar prints. The biggest group is the person who talks the most.
        val person = prints.indices.map { i -> prints.indices.filter { j -> cosine(prints[i], prints[j]) > SAME_SPEAKER } }.maxWith(compareBy({ it.size }, { g -> g.sumOf { tried[it].score.toDouble() } }))
        if (prints.size >= 4 && person.size < 2) throw CloneException("The voice keeps changing in this recording. Use one with a single person talking.")
        val group = person.sortedByDescending { tried[it].score }.take(BEST); val kept = group.map { prints[it] }

        val mean = FloatArray(EMBEDDING) { d -> kept.sumOf { it[d].toDouble() }.toFloat() / kept.size }
        stage(Stage.Learning, 1f)
        return Learned(mean, group.sumOf { minOf(WINDOW, pcm.samples - tried[it].start) } / SAMPLE_RATE, pcm.seconds, group.map { tried[it].snr }.average().toFloat(), kept.map { cosine(it, mean) }.average().toFloat(), person.size < prints.size)
    }
    /** How much the finished clone sounds like the person, from what it said. Clones from talking reach .62 to .79, from singing .33 to .44. */
    fun compare(said: FloatArray, print: FloatArray, encoder: File, threads: Int): Float = SpeakerEncoder(encoder, threads).use { cosine(it.embed(said), print) }
    /** Below this a clone doesn't really sound like the person. */
    const val ALIKE = .53f
    internal fun level(x: FloatArray): FloatArray { val g = (.08f / maxOf(1e-4f, rms(x))).coerceIn(.2f, 12f); return FloatArray(x.size) { (x[it] * g).coerceIn(-1f, 1f) } }
    /** Windows from one person score 0.66 or more against each other, different people 0.37 or less (LibriSpeech dev-clean). */
    const val SAME_SPEAKER = .5f
}

class SpeakerEncoder(file: File, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { it.setIntraOpNumThreads(threads); it.setCPUArenaAllocator(false); it.setMemoryPatternOptimization(false); env.createSession(file.path, it) }
    fun embed(said: FloatArray): FloatArray = OnnxTensor.createTensor(env, FloatBuffer.wrap(VoiceCloner.level(said)), longArrayOf(1, said.size.toLong())).use { t ->
        session.run(mapOf("wav" to t)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(EMBEDDING).also { b.get(it) } } }
    }
    override fun close() = session.close()
}
