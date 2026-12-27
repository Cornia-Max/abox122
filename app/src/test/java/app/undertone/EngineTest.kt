package app.undertone

import app.undertone.engine.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

fun f32(f: File): FloatArray = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also { b.get(it) } }

class EngineTest {
    private val assets = File("src/main/assets/models")
    private val fixture = File("src/test/fixture")
    private fun load(n: String) = File(assets, n).readBytes()
    /** Set UNDERTONE_FP32 to a folder with the full-precision graphs and their expected out.f32 for the strict check. */
    private val full = System.getenv("UNDERTONE_FP32")?.let(::File)
    private fun loadFull(n: String) = File(full, n.replace(".int8", "")).readBytes()

    /** Same input, voice and noise as the Python reference (tools/reference.py) must give the same waveform. */
    @Test fun matchesReference() {
        val noise = f32(File(fixture, "noise.f32")); var at = 0
        val expected = f32(File(full ?: fixture, "out.f32")); val input = f32(File(fixture, "in.f32"))
        VoiceModels(2, if (full != null) ::loadFull else ::load).use { m ->
            val c = StreamingConverter(m, m.timbre(f32(File(fixture, "emb.f32"))), 2) { noise[at++] }
            val out = FloatQueue()
            for (i in 0..input.size - CHUNK step CHUNK) out.add(c.push(input.copyOfRange(i, i + CHUNK)))
            assertEquals(expected.size, out.size)
            val got = out.peek(out.size); var e = 0.0; var s = 1e-12
            for (i in got.indices) { e += (got[i] - expected[i]).toDouble().pow(2); s += expected[i].toDouble().pow(2) }
            val snr = 10 * log10(s / (e + 1e-20)); println("SNR against reference: %.1f dB".format(snr))
            // int8 kernels round differently between ONNX Runtime builds; full precision has to match closely.
            assertTrue("SNR $snr", snr > if (full != null) 60 else 15)
        }
    }

    private fun tone(hz: Double, n: Int, sr: Int) = FloatArray(n) { (.4 * sin(2 * PI * hz * it / sr) + .2 * sin(4 * PI * hz * it / sr)).toFloat() }

    @Test fun resamplerKeepsPitchAndRejectsAliases() {
        val r = Resampler(48_000, 16_000); val q = FloatQueue()
        tone(200.0, 96_000, 48_000).toList().chunked(1000).forEach { q.add(r.push(it.toFloatArray())) }
        assertEquals(32_000f, q.size.toFloat(), 80f)
        assertEquals(200f, medianPitch(q.peek(q.size))!!, 4f)
        val high = Resampler(48_000, 16_000).push(FloatArray(48_000) { sin(2 * PI * 11_000 * it / 48_000).toFloat() })
        assertTrue("alias ${rms(high)}", rms(high) < .01f)
        // Going up must keep every original sample in place, or converted videos would drift.
        val x = tone(200.0, 16_000, 16_000); val y = Resampler(16_000, 48_000).run { push(x.copyOf(7000)) + push(x.copyOfRange(7000, 16_000)) }
        assertTrue(y.size > 47_800); for (i in 100 until 15_900) assertEquals(x[i], y[i * 3], .01f)
    }

    @Test fun gateMutesSilenceButKeepsOnsets() {
        val s = SpeechShaper().apply { expression = 0f }
        val x = FloatArray(48_000) { if (it in 16_000 until 32_000) .3f * sin(it * .08f) else .0005f * sin(it * .9f) }
        s.input(x); val y = s.output(x)
        assertTrue(rms(y, 4000, 8000) < 1e-4f)
        assertEquals(rms(x, 16_000, 800), rms(y, 16_000, 800), .02f)
        assertTrue(rms(y, 40_000, 7000) < 1e-4f)
    }

    /** Renders *.in.f32 clips through the full live chain, for scoring by ear or by tool. Runs only when UNDERTONE_CLIPS is set. */
    @Test fun renderClips() {
        val dir = File(System.getenv("UNDERTONE_CLIPS") ?: return)
        val voices = org.json.JSONObject(File("src/main/assets/presets.json").readText())
        VoiceModels(1, ::load).use { m ->
            dir.listFiles { f -> f.name.endsWith(".in.f32") }!!.sorted().forEach { f ->
                val (id, voice) = f.name.removeSuffix(".in.f32").split("_")
                val e = voices.getJSONObject(voice).getJSONArray("emb"); val t = m.timbre(FloatArray(EMBEDDING) { e.getDouble(it).toFloat() })
                val x = f32(f)
                for ((tag, amount) in listOf("plain" to 0f, "melody" to 1f)) {
                    val chain = VoiceChain(m, t, 2, gaussianSource(3)).apply { melody = amount; expression = if (amount > 0) .6f else 0f }
                    val out = FloatQueue()
                    for (i in 0..x.size - CHUNK step CHUNK) out.add(chain.push(x.copyOfRange(i, i + CHUNK)))
                    repeat(5) { out.add(chain.push(FloatArray(CHUNK))) }
                    val y = out.peek(out.size); val b = ByteBuffer.allocate(y.size * 4).order(ByteOrder.LITTLE_ENDIAN); y.forEach { b.putFloat(it) }
                    File(dir, "${id}_$voice.$tag.f32").writeBytes(b.array())
                }
            }
        }
    }

    @Test fun melodyTransferLeavesAudioAloneWhenOff() {
        val x = tone(150.0, 32_000, SAMPLE_RATE); val t = MelodyTransfer(); val q = FloatQueue()
        for (i in 0 until 32_000 step 1600) { val c = x.copyOfRange(i, i + 1600); t.input(c); q.add(t.output(c)) }
        assertTrue(q.size > 30_000); assertArrayEquals(x.copyOf(q.size), q.peek(q.size), 1e-6f)
    }

    @Test fun manualPitchKeepsLengthAndMovesPitch() {
        for (st in floatArrayOf(-3f, 4f)) {
            val x = tone(150.0, 48_000, SAMPLE_RATE); val t = MelodyTransfer().apply { semitones = st }; val q = FloatQueue()
            for (i in 0 until 48_000 step 2560) { val c = x.copyOfRange(i, min(48_000, i + 2560)); t.input(c); q.add(t.output(c)) }
            assertEquals(150f * 2f.pow(st / 12f), medianPitch(q.peek(24_000, 12_000))!!, 5f)
        }
    }

    /** Makes the built-in voices' preview lines. Runs only when UNDERTONE_PREVIEWS is set; the results are checked in. */
    @Test fun renderPreviews() {
        if (System.getenv("UNDERTONE_PREVIEWS") == null) return
        val voices = org.json.JSONObject(File("src/main/assets/presets.json").readText())
        val x = File("src/main/assets/sample.wav").readBytes().let { b -> ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { s -> FloatArray(s.remaining()) { s.get(it) / 32768f } } }
        File("src/main/assets/previews").mkdirs()
        VoiceModels(2, ::load).use { m ->
            for (name in voices.keys()) {
                val e = voices.getJSONObject(name).getJSONArray("emb"); val c = VoiceChain(m, m.timbre(FloatArray(EMBEDDING) { e.getDouble(it).toFloat() }), 3, gaussianSource(5)).apply { melody = .6f; expression = .6f }
                val out = FloatQueue(); var at = 0
                while (at < x.size + CHUNK * 4) { out.add(c.push(FloatArray(CHUNK) { x.getOrElse(at + it) { 0f } })); at += CHUNK }
                val y = out.peek(x.size); val b = ByteBuffer.allocate(44 + y.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                b.put("RIFF".toByteArray()).putInt(36 + y.size * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(y.size * 2)
                y.forEach { b.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
                File("src/main/assets/previews/$name.wav").writeBytes(b.array())
            }
        }
    }

    @Test fun sonagramFindsTheToneAndKeepsLanesInStep() {
        val x = tone(1000.0, 32_000, SAMPLE_RATE); val p = Sonagram.of(x); val r = Sonagram.ROWS
        assertEquals(32_000 / Sonagram.HOP.toFloat(), p.width.toFloat(), 2f)
        val c = p.width / 2; val loudest = (0 until r).maxBy { p.data[c * r + it].toInt() and 255 }
        assertEquals(1000f, (loudest + .5f) * 4000 / r, 60f)
        // The first outputs are short while the converter warms up; the picture must stay aligned with the clock.
        val s = Scope(); s.push(x.copyOf(CHUNK), FloatArray(0)); s.push(x.copyOf(CHUNK), x.copyOf(CHUNK))
        assertEquals(20L, s.written)
        assertTrue((0 until 10 * r).all { s.lanes[1][it].toInt() == 0 }); assertTrue((10 * r until 20 * r).any { s.lanes[1][it].toInt() != 0 })
    }
}
