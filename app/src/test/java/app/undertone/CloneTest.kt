package app.undertone

import app.undertone.clone.*
import app.undertone.engine.*
import app.undertone.data.cosine
import app.undertone.media.PcmFile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Learning a voice from difficult recordings. Runs only when UNDERTONE_CLONE names a folder with the speaker encoder
 * and 16 kHz 16-bit clips: messy (one speaker among noise, music, clipping and a second person), target, other, ...
 */
class CloneTest {
    private val dir = System.getenv("UNDERTONE_CLONE")?.let(::File)
    private fun learn(n: String, voice: PcmFile? = null): Learned { val f = PcmFile(File(dir, "$n.pcm")); VoiceCloner.check(f); val p = Clip(f, voice); return VoiceCloner.learn(p, VoiceCloner.choose(p) { _, _ -> }, File(dir, "speaker.int8.onnx"), 3) { _, _ -> } }

    @Test fun findsTheRightPersonInAMessyRecording() {
        assumeTrue(dir != null)
        val m = learn("messy"); val target = learn("target"); val other = learn("other"); val short = learn("twenty")
        println("CLONE messy: used ${m.usedSeconds} of ${m.totalSeconds} s, snr ${m.snr}, consistency ${m.consistency}, others left out ${m.droppedOthers}, grade ${m.grade}")
        println("CLONE messy vs target ${cosine(m.embedding, target.embedding)}, vs the other person ${cosine(m.embedding, other.embedding)}; 20 s clip vs target ${cosine(short.embedding, target.embedding)}")
        assertTrue(cosine(m.embedding, target.embedding) > .85f); assertTrue(cosine(m.embedding, other.embedding) < .4f)
    }
    /** A high voice is as good as any other. With music behind it, it works or says why not, but never blames the voice. */
    @Test fun learnsAHighVoiceAlsoWithSomeMusicBehindIt() {
        assumeTrue(dir != null); val alone = learn("high"); println("CLONE high: used ${alone.usedSeconds} of ${alone.totalSeconds} s, consistency ${alone.consistency}")
        for (db in listOf(20, 12, 6, 0)) println("CLONE high, music $db dB below: " + runCatching { learn("song$db") }.fold({ "alike ${cosine(it.embedding, alone.embedding)}, used ${it.usedSeconds} s, grade ${it.grade}" }, { it.message }))
        assertTrue(cosine(learn("song20").embedding, alone.embedding) > .7f)
    }
    /** Two songs, a woman singing with the band as loud as she is. The clone is made and then judged the way the app does it. */
    @Test fun takesTheMusicOutAndKnowsWhenACloneIsPoor() {
        assumeTrue(dir != null); val encoder = File(dir, "speaker.int8.onnx"); val sample = app.undertone.media.readWav(File("src/main/assets/sample.wav").inputStream())
        fun power(x: FloatArray): Double { return x.sumOf { it * it.toDouble() } }
        fun off(x: FloatArray, y: FloatArray) = FloatArray(minOf(x.size, y.size)) { x[it] - y[it] }
        Separator(File(dir, "vocals.int8.onnx"), 2).use { s -> VoiceModels(2) { File("src/main/assets/models/$it").readBytes() }.use { m ->
            fun alike(l: Learned): Float { val c = VoiceChain(m, m.timbre(l.embedding), 2); val out = FloatQueue(); for (at in 0 until sample.size + CHUNK * 4 step CHUNK) out.add(c.push(FloatArray(CHUNK) { sample.getOrElse(at + it) { 0f } })); return VoiceCloner.compare(out.peek(sample.size), l.embedding, encoder, 2) }
            for (n in listOf("target", "other", "twenty")) { assertFalse(n, s.hasMusic(PcmFile(File(dir, "$n.pcm"))) {}); val a = alike(learn(n)); println("CLONE $n: talking, no music, clone alike $a"); assertTrue("$a", a > VoiceCloner.ALIKE) }
            for (n in listOf("f1", "f2")) {
                val song = PcmFile(File(dir, "${n}mix.pcm")); val out = File.createTempFile("voice", ".pcm"); assertTrue(s.hasMusic(song) {}); val t = System.nanoTime()
                s.clean(song, out) { if (it > .5f && out.length() < 1) fail() }; val took = (System.nanoTime() - t) / 1e9
                java.io.RandomAccessFile(out, "rw").use { it.setLength(Separator.STEP * 2L * 2 + 333) }; s.clean(song, out) {} // closed partway: goes on from the last whole step
                val voice = PcmFile(out); assertEquals(song.samples, voice.samples); val truth = PcmFile(File(dir, "${n}clean.pcm")).read(0, song.samples); val x = song.read(0, song.samples)
                val before = 10 * kotlin.math.log10(power(truth) / power(off(x, truth))); val after = 10 * kotlin.math.log10(power(truth) / power(off(voice.read(0, song.samples), truth)))
                val a = alike(learn("${n}mix", voice)); println("CLONE $n: ${song.seconds} s of song in $took s, voice over music $before dB before, $after dB after, clone alike $a"); out.delete()
                assertTrue(after - before > 11); assertTrue("$a", a < VoiceCloner.ALIKE)
            }
        } }
    }
    @Test fun refusesWhatItCannotClone() {
        assumeTrue(dir != null)
        for ((n, words) in listOf("music" to "No clear voice", "three" to "too short")) {
            val e = assertThrows(CloneException::class.java) { learn(n) }; println("CLONE $n: ${e.message}"); assertTrue(e.message, words in e.message!!)
        }
    }

    /** Fetches the real 387 MB file, stopping partway and carrying on. Runs only when UNDERTONE_DOWNLOAD names a folder. */
    @Test fun downloadCarriesOnWhereItStopped() {
        val to = System.getenv("UNDERTONE_DOWNLOAD")?.let(::File); assumeTrue(to != null)
        to!!.deleteRecursively(); val e = ModelFile(to); val part = File(e.file.path + ".part"); var n = 0L
        e.download({ true }, { n > ModelFile.BYTES * .3 }) { n = it.have }; val half = part.length(); assertFalse(e.ready); assertTrue(half > ModelFile.BYTES / 4)
        var first = -1L; e.download({ true }, { false }) { if (first < 0) first = it.have }
        println("CLONE download stopped at ${half / 1_000_000} MB, carried on from ${first / 1_000_000} MB, complete ${e.ready}")
        assertTrue(e.ready); assertEquals(half, first); assertFalse(part.exists())
    }
}
