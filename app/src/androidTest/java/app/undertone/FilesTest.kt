package app.undertone

import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.undertone.engine.SAMPLE_RATE
import app.undertone.engine.rms
import app.undertone.live.Studio
import app.undertone.media.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Every kind of file people upload, through the real Android decoders and muxer. */
@RunWith(AndroidJUnit4::class)
class FilesTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App
    private fun file(n: String) = File(app.cacheDir, n).also { f -> InstrumentationRegistry.getInstrumentation().context.assets.open(n).use { i -> f.outputStream().use { i.copyTo(it) } } }
    private fun env(x: FloatArray) = FloatArray(x.size / 800) { rms(x, it * 800, 800) }
    /** How far [b] sits behind [a], in ms, by matching loudness curves. */
    private fun lag(a: FloatArray, b: FloatArray): Int { val x = env(a); val y = env(b); return (-20..30).maxBy { d -> var s = 0f; for (i in x.indices) s += x[i] * y.getOrElse(i + d) { 0f }; s } * 50 }

    @Test fun readsEveryFormat() {
        val original = app.engine.sample(); val problems = ArrayList<String>()
        for (n in listOf("clip.mp3", "clip.m4a", "clip.wav", "clip.ogg", "clip.flac", "clip.mp4", "clip.webm", "clip.mkv", "late.mov")) {
            val r = runCatching {
                val u = Uri.fromFile(file(n)); val i = probe(app, u); val p = decode(app, u, File(app.cacheDir, "t.pcm"), 60) {}; val x = p.read(0, p.samples)
                val late = lag(original, x); val want = if (n == "late.mov") 800 else 0
                println("FILES $n video=${i.videoType} ${"%.2f".format(x.size / 16000f)} s, lag $late ms, level ${"%.3f".format(rms(x))}")
                if (kotlin.math.abs(late - want) > 100) problems += "$n is off by ${late - want} ms"
                if (rms(x) < rms(original) * .5f) problems += "$n is too quiet"
            }
            r.exceptionOrNull()?.let { problems += "$n: $it" }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun explainsWhatItCannotUse() {
        for ((n, words) in listOf("silent.mp4" to "no sound", "broken.mp3" to "can't open")) {
            val e = assertThrows(IOException::class.java) { probe(app, Uri.fromFile(file(n))) }; assertTrue(e.message, words in e.message!!)
        }
    }

    private fun tracks(f: File) = MediaExtractor().run { setDataSource(f.path); (0 until trackCount).map { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!! }.also { release() } }

    /** The picture is copied and the sound replaced, for each kind of container, without the voice model in between. */
    @Test fun rebuildsVideosInStep() {
        val original = app.engine.sample()
        for ((n, late) in listOf("clip.mp4" to 0, "late.mov" to 800, "clip.webm" to 0)) {
            val u = Uri.fromFile(file(n)); val type = probe(app, u).videoType!!; val box = containerFor(type)!!
            val pcm = decode(app, u, File(app.cacheDir, "v.pcm"), 60) {}; val sound = File(app.cacheDir, "v.$box"); val out = File(app.getExternalFilesDir(null), "rebuilt_$n.$box")
            SoundWriter(sound, box == "webm").use { it.write(pcm.read(0, pcm.samples)) }; joinSound(app, u, sound, out) {}
            val back = decode(app, Uri.fromFile(out), File(app.cacheDir, "v.pcm"), 60) {}; val lag = lag(original, back.read(0, back.samples))
            println("FILES rebuilt $n -> $box ${tracks(out)} ${back.samples / 16000f} s, lag $lag ms")
            assertTrue(type in tracks(out)); assertTrue("$n: sound is off by ${lag - late} ms", kotlin.math.abs(lag - late) <= 100)
        }
    }

    /** The whole thing, from upload to finished video. Slow on emulators, where the voice model has no fast path. */
    @Test fun convertsAVideo() = runBlocking {
        app.studio.load(Uri.fromFile(file("short.mp4")), "holiday"); withTimeout(120_000) { while (app.studio.state.value.source == null) { assertNull(app.studio.state.value.note); delay(100) } }
        val t0 = System.currentTimeMillis(); app.studio.convert(app.voices[null]); withTimeout(900_000) { while (app.studio.state.value.busy) delay(200) }
        val s = app.studio.state.value; assertNull(s.note); val out = s.done!!
        println("FILES converted in ${(System.currentTimeMillis() - t0) / 1000f} s -> ${out.name} ${out.length()} bytes ${tracks(out)}")
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), tracks(out).toSet()); assertTrue(app.clips.clips.value.any { it.file == out && it.isVideo && it.frame != null })
        out.copyTo(File(app.getExternalFilesDir(null), "converted.mp4"), true); Unit
    }
}
