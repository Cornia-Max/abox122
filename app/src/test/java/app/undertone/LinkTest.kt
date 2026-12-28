package app.undertone

import app.undertone.engine.*
import app.undertone.link.Maker
import app.undertone.link.Relay
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/** The voice inside other apps: making the copy, and carrying the sound there and back. */
class LinkTest {
    private fun signer(dir: File): ApkSigner.SignerConfig {
        val ks = File(dir, "k.jks"); val home = System.getProperty("java.home")
        assertEquals(0, ProcessBuilder("$home/bin/keytool", "-genkeypair", "-keystore", ks.path, "-storepass", "123456", "-alias", "a", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=t", "-validity", "9999").redirectErrorStream(true).start().apply { inputStream.readBytes() }.waitFor())
        val s = KeyStore.getInstance("JKS").apply { ks.inputStream().use { load(it, "123456".toCharArray()) } }
        return ApkSigner.SignerConfig.Builder("a", s.getKey("a", "123456".toCharArray()) as PrivateKey, listOf(s.getCertificate("a") as X509Certificate)).build()
    }
    private fun dexes(apk: File) = ZipFile(apk).use { z -> z.entries().asSequence().filter { it.name.matches(Regex("classes\\d*\\.dex")) }.associate { it.name to z.getInputStream(it).readBytes() } }
    private fun calls(dex: ByteArray, only: (String) -> Boolean = { true }) = DexBackedDexFile(null, dex).classes.filter { only(it.type) }.flatMap { c -> c.methods.flatMap { m -> m.implementation?.instructions?.mapNotNull { ((it as? ReferenceInstruction)?.reference as? MethodReference)?.let { r -> "${r.definingClass}->${r.name}" } }.orEmpty() } }

    /** Needs the test app: ./gradlew :testcall:assembleDebug */
    @Test fun makesAnAppVoiceReady() {
        val apk = File("../testcall/build/outputs/apk/debug/testcall-debug.apk"); assumeTrue(apk.exists())
        val dir = Files.createTempDirectory("maker").toFile()
        try {
            val guest = File("build").walk().first { it.name == "guest.dex" }.readBytes()
            val t0 = System.nanoTime()
            val out = Maker(guest, signer(dir), 33).make(listOf(apk), File(dir, "out")) {}.single()
            println("LINK made ${apk.length() / 1000} kB -> ${out.length() / 1000} kB in ${(System.nanoTime() - t0) / 1_000_000} ms")
            val before = dexes(apk); val after = dexes(out)
            assertEquals(before.size + 1, after.size)
            for (i in 1..after.size) assertTrue(if (i == 1) "classes.dex" in after else "classes$i.dex" in after)
            assertArrayEquals("the app's own code is untouched", before["classes.dex"], after["classes${after.size}.dex"])
            val front = after.getValue("classes.dex")
            assertTrue("app.undertone.guest is aboard", DexBackedDexFile(null, front).classes.any { it.type == "Lapp/undertone/guest/Mic;" })
            val theirs = calls(front) { !it.startsWith("Lapp/undertone/guest/") }
            assertTrue(theirs.contains("Lapp/undertone/guest/Mic;->read")); assertTrue(theirs.contains("Lapp/undertone/guest/Mic;->hasSystemFeature"))
            assertFalse("no direct microphone read is left", theirs.contains("Landroid/media/AudioRecord;->read"))
            assertTrue("org.webrtc's recorder is one of them", DexBackedDexFile(null, front).classes.any { it.type.startsWith("Lorg/webrtc/audio/WebRtcAudioRecord") })
            val v = ApkVerifier.Builder(out).setMinCheckedPlatformVersion(26).build().verify(); assertTrue(v.errors.toString(), v.isVerified)
            // Libraries that Android maps straight from the package have to stay uncompressed.
            ZipFile(apk).use { a -> ZipFile(out).use { b -> for (e in a.entries()) if (!e.name.startsWith("META-INF/")) { val o = b.getEntry(e.name); assertNotNull(e.name, o); if (e.name != "classes.dex") { assertEquals(e.name, e.crc, o.crc); assertEquals(e.name, e.method, o.method) } } } }
        } finally { dir.deleteRecursively() }
    }

    /** A 48 kHz call in 10 ms steps, in real time, with the real voice: same words out, no holes, steady delay. */
    @Test fun carriesACallInRealTime() {
        val assets = File("src/main/assets"); val x = f32(File("src/test/fixture/in.f32")).let { s -> FloatArray(SAMPLE_RATE * 12) { s[it % s.size] } }
        val rate = 48_000; val up = Resampler(SAMPLE_RATE, rate).push(x); val step = rate / 100
        VoiceModels(2) { File(assets, "models/$it").readBytes() }.use { m ->
            val c = VoiceChain(m, m.timbre(f32(File("src/test/fixture/emb.f32"))), 2); repeat(3) { c.push(FloatArray(CHUNK)) }
            val r = Relay(this, rate); var stop = false; val direct = FloatQueue()
            val engine = thread { while (!stop) { val i = r.next { !stop } ?: break; val y = c.push(i); direct.add(y); r.put(y) } }
            val got = FloatArray(up.size / step * step); val t0 = System.nanoTime(); var worst = 0L
            for (at in got.indices step step) {
                val wait = t0 + (at / step) * 10_000_000L - System.nanoTime(); if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                val b = ByteBuffer.allocate(step * 2).order(ByteOrder.LITTLE_ENDIAN); for (i in 0 until step) b.putShort((up[at + i] * 32767).toInt().coerceIn(-32768, 32767).toShort())
                val t = System.nanoTime(); val back = r.swap(b.array()); worst = maxOf(worst, System.nanoTime() - t)
                assertEquals(step * 2, back.size); val s = ByteBuffer.wrap(back).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); for (i in 0 until step) got[at + i] = s[i] / 32768f
            }
            stop = true; engine.join()
            // Line the call up with what the voice engine made; the difference is the delay the queues add.
            val want = Resampler(SAMPLE_RATE, rate).push(direct.peek(direct.size)); val e1 = envelope(want); val e2 = envelope(got)
            val lag = (0..80).maxBy { d -> var s = 0.0; for (i in 0 until e2.size - d) if (i < e1.size) s += e1[i] * e2[i + d]; s }
            var same = 0.0; var a = 1e-9; var b = 1e-9; for (i in 100 until minOf(e1.size, e2.size - lag)) { same += e1[i] * e2[i + lag]; a += e1[i] * e1[i]; b += e2[i + lag] * e2[i + lag] }
            val match = same / Math.sqrt(a * b); println("LINK voice arrives ${lag * 10} ms after speaking, match ${"%.3f".format(match)}, slowest hand-over ${worst / 1000} us")
            assertTrue("match $match", match > .97); assertTrue("delay $lag", lag in 20..60)
        }
    }
    /**
     * A busy phone, on a made-up clock: the voice takes anywhere from 50 to 130 ms per step, and every few seconds the
     * app's microphone thread is held up and then catches up all at once. The tone that goes in
     * has pauses like speech, but they're only very quiet, never fully silent, so any gap shows.
     */
    @Test fun staysWholeOnABusyPhone() {
        for (step in listOf(480, 960, 48_000 / 4)) {
            var now = 0L; val r = Relay(this, 48_000) { now }; val dice = java.util.Random(7); val due = ArrayDeque<Pair<Long, FloatArray>>(); var free = 0L; var phase = 0; var late = 0
            val ms = step / 48; var gaps = 0; var total = 0; var owed = 0; var pause = 0
            while (now < 60_000) {
                now += ms; owed++
                if (now % 3700 < ms) pause = 30 + dice.nextInt(90)
                if (pause > 0) { pause -= ms } else while (owed > 0) { owed--
                    val b = ByteBuffer.allocate(step * 2).order(ByteOrder.LITTLE_ENDIAN); for (i in 0 until step) { val loud = if (phase % 81_600 < 57_600) 9000 else 45; b.putShort((loud * Math.sin(2 * Math.PI * 300 * phase++ / 48_000)).toInt().toShort()) }
                    val y = ByteBuffer.wrap(r.swap(b.array())).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    if (now > 10_000) { var zeros = 0; for (i in 0 until step) if (y[i].toInt() == 0) zeros++; total++; if (zeros > step / 3) gaps++ }
                }
                while (r.waiting > 0) { val x = r.next { true }!!; free = maxOf(free, now) + 50 + dice.nextInt(80); due.add(free to x) }
                while (due.isNotEmpty() && due.first().first <= now) r.put(due.removeFirst().second)
                late = maxOf(late, r.held * 1000 / 48_000)
            }
            println("LINK busy phone, $ms ms at a time: $gaps gaps in $total after the first 10 s, at most $late ms held back"); assertFalse(r.behind())
            assertTrue("$ms ms: $gaps gaps of $total", gaps * ms <= 100); assertTrue("held $late ms", late < 900)
        }
    }
    private fun envelope(x: FloatArray) = DoubleArray(x.size / 480) { rms(x, it * 480, 480).toDouble() }
}
