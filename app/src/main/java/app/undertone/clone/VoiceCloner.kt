package app.undertone.clone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.undertone.data.cosine
import app.undertone.engine.EMBEDDING
import app.undertone.engine.SAMPLE_RATE
import app.undertone.engine.medianPitch
import app.undertone.engine.rms
import app.undertone.media.PcmFile
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.log10
import kotlin.math.max

/** The speaker encoder is only needed to learn a new voice, so it is fetched once, on request, and checked. */
class EncoderFile(dir: File) {
    val file = File(dir, "encoder/speaker.int8.onnx")
    val ready get() = file.length() == BYTES
    fun download(progress: (Float) -> Unit, cancelled: () -> Boolean) {
        if (ready) return
        file.parentFile!!.mkdirs()
        if (file.parentFile!!.usableSpace < BYTES + 200_000_000) throw IOException("Not enough free space. Cloning needs about 600 MB free.")
        val part = File(file.path + ".part"); if (part.length() > BYTES) part.delete()
        val c = URL(LINK).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        if (part.length() > 0) c.setRequestProperty("Range", "bytes=${part.length()}-")
        try {
            val code = c.responseCode
            if (code == 429) throw IOException("The download server is busy. Try again in a few minutes.")
            if (code != 200 && code != 206 && code != 416) throw IOException("The download failed (error $code). Try again later.")
            if (code != 416) java.io.FileOutputStream(part, code == 206).use { o ->
                c.inputStream.use { i -> val b = ByteArray(1 shl 16); while (true) { if (cancelled()) return; val n = i.read(b); if (n < 0) break; o.write(b, 0, n); progress(part.length() / BYTES.toFloat()) } }
            }
        } catch (e: java.net.UnknownHostException) { throw IOException("No internet connection. Cloning needs it once, for this download.") }
        catch (e: java.net.SocketException) { throw IOException(DROPPED) } catch (e: java.net.SocketTimeoutException) { throw IOException(DROPPED) } catch (e: java.net.ProtocolException) { throw IOException(DROPPED) }
        finally { c.disconnect() }
        if (part.length() < BYTES) throw IOException(DROPPED)
        val d = MessageDigest.getInstance("SHA-256"); part.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        if (d.digest().joinToString("") { "%02x".format(it) } != SHA) { part.delete(); throw IOException("The download was damaged. Try again.") }
        part.renameTo(file)
    }
    companion object {
        const val BYTES = 387_106_790L
        private const val DROPPED = "The connection dropped. Try again and the download carries on from where it stopped."
        private const val SHA = "ccd31b45eb2162937b94921d6e64fdd2cf5bf77193ad6f738e85f06a914a95ca"
        private const val LINK = "https://huggingface.co/kiarina/MeanVC2-ONNX/resolve/2db97430c6e315a819daa30e255e14615205a3d1/speaker/speaker.int8.onnx"
    }
}

class Learned(val embedding: FloatArray, val usedSeconds: Int, val totalSeconds: Int, val snr: Float, val consistency: Float, val droppedOthers: Boolean) {
    /** 0..3, from how much clean, consistent speech there was. */
    val grade get() = (if (usedSeconds >= 24) 1 else 0) + (if (snr >= 25) 1 else 0) + (if (consistency >= .75f) 1 else 0)
}

class CloneException(message: String) : IOException(message)

/** One scored stretch of a long recording. */
class Stretch(val start: Int, val snr: Float, val score: Float, val pitch: Float?)

object VoiceCloner {
    const val WINDOW = 8 * SAMPLE_RATE
    private const val PARTS = 20
    private const val BEST = 10

    /** Rates every 8 s of the recording for speech, noise and clipping. Runs in one pass over the file. */
    fun rate(pcm: PcmFile, progress: (Float) -> Unit): List<Stretch> {
        val out = ArrayList<Stretch>(); var at = 0
        while (at + 3 * SAMPLE_RATE <= pcm.samples) {
            val x = pcm.read(at, WINDOW); rate(x)?.let { (snr, score) -> out += Stretch(at, snr, score, null) }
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

    fun learn(pcm: PcmFile, encoder: File, threads: Int, stage: (String, Float) -> Unit): Learned {
        if (pcm.seconds < 5) throw CloneException("That's too short. Use at least 10 seconds of speech; 30 seconds or more is best.")
        stage("Finding the cleanest speech", 0f)
        val good = rate(pcm) { stage("Finding the cleanest speech", it) }
        if (good.isEmpty()) throw CloneException("No clear speech found. Use a recording with one person talking and no music.")
        // Sample the whole recording evenly, taking the cleanest moment of each part. Picking only the cleanest overall
        // would learn whoever had the best microphone instead of whoever the recording is about.
        val parts = minOf(PARTS, good.size)
        val tried = (0 until parts).map { k -> good.subList(k * good.size / parts, (k + 1) * good.size / parts).maxBy { it.score } }
        val prints = SpeakerEncoder(encoder, threads).use { e -> tried.mapIndexed { i, w -> stage("Learning the voice", i / tried.size.toFloat()); e.embed(pcm.read(w.start, WINDOW).also(::level)) } }
        // Everyone who speaks forms a group of similar prints. The biggest group is the person who talks the most.
        val person = prints.indices.map { i -> prints.indices.filter { j -> cosine(prints[i], prints[j]) > SAME_SPEAKER } }.maxWith(compareBy({ it.size }, { g -> g.sumOf { tried[it].score.toDouble() } }))
        if (prints.size >= 4 && person.size < 2) throw CloneException("The voice keeps changing in this recording. Use one with a single person talking.")
        val group = person.sortedByDescending { tried[it].score }.take(BEST); val kept = group.map { prints[it] }

        val pitch = group.mapNotNull { medianPitch(pcm.read(tried[it].start, WINDOW)) }.sorted()
        if (pitch.isNotEmpty() && pitch[pitch.size / 2] > ADULT_PITCH) throw CloneException("This sounds like a child's voice. Undertone only clones adult voices.")
        val mean = FloatArray(EMBEDDING) { d -> kept.sumOf { it[d].toDouble() }.toFloat() / kept.size }
        stage("Learning the voice", 1f)
        return Learned(mean, group.sumOf { minOf(WINDOW, pcm.samples - tried[it].start) } / SAMPLE_RATE, pcm.seconds, group.map { tried[it].snr }.average().toFloat(), kept.map { cosine(it, mean) }.average().toFloat(), person.size < prints.size)
    }
    private fun level(x: FloatArray) { val r = rms(x); if (r > 1e-4f) { val g = (.08f / r).coerceIn(.2f, 12f); for (i in x.indices) x[i] = (x[i] * g).coerceIn(-1f, 1f) } }
    /** Windows from one person score 0.66 or more against each other, different people 0.37 or less (LibriSpeech dev-clean). */
    const val SAME_SPEAKER = .5f
    /** The highest median pitch among 40 adult readers was 246 Hz. Above this a voice is most likely a child's. */
    const val ADULT_PITCH = 260f
}

class SpeakerEncoder(file: File, threads: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { it.setIntraOpNumThreads(threads); it.setCPUArenaAllocator(false); it.setMemoryPatternOptimization(false); env.createSession(file.path, it) }
    fun embed(x: FloatArray): FloatArray = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { t ->
        session.run(mapOf("wav" to t)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(EMBEDDING).also { b.get(it) } } }
    }
    override fun close() = session.close()
}
