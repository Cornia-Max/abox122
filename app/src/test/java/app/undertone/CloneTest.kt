package app.undertone

import app.undertone.clone.CloneException
import app.undertone.clone.EncoderFile
import app.undertone.clone.Learned
import app.undertone.clone.VoiceCloner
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
    private fun learn(n: String): Learned { val p = PcmFile(File(dir, "$n.pcm")); return VoiceCloner.learn(p, VoiceCloner.choose(p) { _, _ -> }, File(dir, "speaker.int8.onnx"), 3) { _, _ -> } }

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
    @Test fun refusesWhatItCannotClone() {
        assumeTrue(dir != null)
        for ((n, words) in listOf("music" to "No clear speech", "three" to "too short")) {
            val e = assertThrows(CloneException::class.java) { learn(n) }; println("CLONE $n: ${e.message}"); assertTrue(e.message, words in e.message!!)
        }
    }

    /** Fetches the real 387 MB file, stopping partway and carrying on. Runs only when UNDERTONE_DOWNLOAD names a folder. */
    @Test fun downloadCarriesOnWhereItStopped() {
        val to = System.getenv("UNDERTONE_DOWNLOAD")?.let(::File); assumeTrue(to != null)
        to!!.deleteRecursively(); val e = EncoderFile(to); val part = File(e.file.path + ".part"); var n = 0L
        e.download({ true }, { n > EncoderFile.BYTES * .3 }) { n = it.have }; val half = part.length(); assertFalse(e.ready); assertTrue(half > EncoderFile.BYTES / 4)
        var first = -1L; e.download({ true }, { false }) { if (first < 0) first = it.have }
        println("CLONE download stopped at ${half / 1_000_000} MB, carried on from ${first / 1_000_000} MB, complete ${e.ready}")
        assertTrue(e.ready); assertEquals(half, first); assertFalse(part.exists())
    }
}
