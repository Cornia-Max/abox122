package app.undertone

import app.undertone.clone.CloneException
import app.undertone.clone.EncoderFile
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
    private fun learn(n: String) = VoiceCloner.learn(PcmFile(File(dir, "$n.pcm")), File(dir, "speaker.int8.onnx"), 3) { _, _ -> }

    @Test fun findsTheRightPersonInAMessyRecording() {
        assumeTrue(dir != null)
        val m = learn("messy"); val target = learn("target"); val other = learn("other"); val short = learn("twenty")
        println("CLONE messy: used ${m.usedSeconds} of ${m.totalSeconds} s, snr ${m.snr}, consistency ${m.consistency}, others left out ${m.droppedOthers}, grade ${m.grade}")
        println("CLONE messy vs target ${cosine(m.embedding, target.embedding)}, vs the other person ${cosine(m.embedding, other.embedding)}; 20 s clip vs target ${cosine(short.embedding, target.embedding)}")
        assertTrue(cosine(m.embedding, target.embedding) > .85f); assertTrue(cosine(m.embedding, other.embedding) < .4f)
    }
    @Test fun refusesWhatItShouldNotOrCannotClone() {
        assumeTrue(dir != null)
        for ((n, words) in listOf("high" to "child", "music" to "No clear speech", "three" to "too short")) {
            val e = assertThrows(CloneException::class.java) { learn(n) }; println("CLONE $n: ${e.message}"); assertTrue(e.message, words in e.message!!)
        }
    }

    /** Fetches the real 387 MB file, stopping partway and carrying on. Runs only when UNDERTONE_DOWNLOAD names a folder. */
    @Test fun downloadCarriesOnWhereItStopped() {
        val to = System.getenv("UNDERTONE_DOWNLOAD")?.let(::File); assumeTrue(to != null)
        to!!.deleteRecursively(); val e = EncoderFile(to); val part = File(e.file.path + ".part"); var p = 0f
        e.download({ p = it }) { p > .3f }; val half = part.length(); assertFalse(e.ready); assertTrue(half > EncoderFile.BYTES / 4)
        var first = -1f; e.download({ if (first < 0) first = it }) { false }
        println("CLONE download stopped at ${half / 1_000_000} MB, carried on from ${(first * EncoderFile.BYTES / 1_000_000).toInt()} MB, complete ${e.ready}")
        assertTrue(e.ready); assertTrue(first >= half / EncoderFile.BYTES.toFloat()); assertFalse(part.exists())
    }
}
