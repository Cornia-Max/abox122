package app.undertone

import app.undertone.clone.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

/** The download on a bad day: a small file from a server that misbehaves on purpose. */
class DownloadTest {
    private val piece = 100_000L; private val data = ByteArray(1_030_000).also { java.util.Random(1).nextBytes(it) }
    private val sums = data.toList().chunked(piece.toInt()).map { p -> MessageDigest.getInstance("SHA-256").digest(p.toByteArray()).joinToString("") { "%02x".format(it) } }
    private val dir = File.createTempFile("enc", "").apply { delete(); mkdirs() }; private val part = File(dir, "encoder/speaker.int8.onnx.part")
    private val server = ServerSocket(0); private val asked = ArrayList<Int>(); private var naps = 0L

    /** What the server does with each connection in turn; the last one goes for all that follow. */
    private class Turn(val cut: Int = Int.MAX_VALUE, val status: Int = 0, val noRange: Boolean = false, val damage: Int = -1, val page: Boolean = false)
    private var turns = listOf(Turn())

    @Before fun serve() { thread(isDaemon = true) { while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; runCatching { answer(s) }; s.close() } } }
    @After fun stop() { server.close(); dir.deleteRecursively() }
    private fun answer(s: Socket) {
        val r = s.getInputStream().bufferedReader(); var from = 0; while (true) { val l = r.readLine() ?: return; if (l.isEmpty()) break; if (l.startsWith("Range:")) from = l.substringAfter("bytes=").substringBefore("-").toInt() }
        val t = turns[minOf(asked.size, turns.size - 1)]; asked += from; val o = s.getOutputStream()
        if (t.status != 0) return o.write("HTTP/1.1 ${t.status} Sorry\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        if (t.page) return o.write("HTTP/1.1 200 OK\r\nContent-Length: 12\r\nConnection: close\r\n\r\nPlease login".toByteArray())
        val at = if (t.noRange) 0 else from; val body = data.copyOfRange(at, data.size); if (t.damage >= at) body[t.damage - at] = (body[t.damage - at] + 1).toByte()
        o.write("HTTP/1.1 ${if (at > 0) "206 Partial" else "200 OK"}\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); o.write(body, 0, minOf(t.cut, body.size)); o.flush()
    }
    private fun file(link: String = "http://127.0.0.1:${server.localPort}/f") = EncoderFile(dir, link, data.size.toLong(), piece, sums) { naps += it }
    private fun EncoderFile.get(online: () -> Boolean = { true }, tell: (EncoderFile.Now) -> Unit = {}) = download(online, { false }, tell)
    private fun whole(e: EncoderFile) { assertTrue(e.ready); assertArrayEquals(data, e.file.readBytes()); assertFalse(part.exists()) }

    @Test fun everyByteIsKeptWhenTheConnectionKeepsDropping() {
        turns = List(20) { Turn(cut = 47_113) } + Turn(); val e = file(); var least = 0L; e.get { assertTrue("went back from $least to ${it.have}", it.have >= least); least = it.have }
        whole(e); assertEquals(List(21) { it * 47_113 }, asked) // each time it asked for exactly the next byte
    }
    @Test fun carriesOnAfterTheAppWasClosed() {
        val a = file(); var n = 0L; turns = listOf(Turn(cut = 333_333), Turn()); runCatching { a.download({ true }, { n >= 333_333 }) { n = it.have; if (it.trouble != null) n = 333_333 } }
        assertEquals(333_333L, part.length()); val b = file(); assertEquals(333_333L, b.have); b.get(); whole(b); assertEquals(listOf(0, 333_333), asked)
    }
    @Test fun aNetworkThatIgnoresRangesLosesNothing() { turns = listOf(Turn(cut = 500_000), Turn(noRange = true)); val e = file(); var least = 0L; e.get { assertTrue(it.have >= least); least = it.have }; whole(e) }
    @Test fun aDamagedPieceCostsOnlyThatPiece() { turns = listOf(Turn(damage = 512_345), Turn()); val e = file(); e.get(); whole(e); assertEquals(listOf(0, 500_000), asked) }
    @Test fun damageLeftByAFlatBatteryIsFound() {
        part.parentFile!!.mkdirs(); part.writeBytes(data.copyOf(850_000)); RandomAccessFile(part, "rw").use { it.seek(420_000); it.write(ByteArray(3000)) }
        val e = file(); e.get(); whole(e); assertEquals(listOf(400_000), asked)
    }
    @Test fun waitsWhileOffline() { var n = 0; val e = file(); val said = ArrayList<String?>(); e.get({ n++ > 200 }) { said += it.trouble }; whole(e); assertTrue(said.first()!!.startsWith("Waiting for the internet")); assertTrue(naps >= 200_000) }
    @Test fun saysWhenTheNetworkBlocksIt() {
        part.parentFile!!.mkdirs(); part.writeBytes(data.copyOf(250_000)); val e = file("http://nowhere.invalid/f"); val x = assertThrows(DownloadException::class.java) { e.get() }
        println("DOWNLOAD ${x.message}"); assertTrue(x.blocked); assertFalse("internet connection" in x.message!!); assertEquals(250_000L, e.have); assertTrue("gave up after ${naps / 1000} s", naps in 20_000..90_000)
    }
    @Test fun aSignInPageIsNotTheFile() { turns = listOf(Turn(cut = 200_000), Turn(page = true)); val e = file(); val x = assertThrows(DownloadException::class.java) { e.get() }; assertTrue(x.message!!, "sign in" in x.message!!); assertEquals(200_000L, e.have) }
    @Test fun aBusyServerIsAskedAgain() { turns = listOf(Turn(status = 503), Turn(status = 429), Turn()); val e = file(); e.get(); whole(e) }
    @Test fun takesACopyFromTheBrowserButNothingElse() {
        val e = file(); assertThrows(DownloadException::class.java) { e.adopt(ByteArray(2_000_000).inputStream(), { false }) {} }; assertThrows(DownloadException::class.java) { e.adopt(data.copyOf(900_000).inputStream(), { false }) {} }
        assertFalse(e.ready); e.adopt(data.inputStream(), { false }) {}; whole(e); assertEquals(0, asked.size)
    }
}
