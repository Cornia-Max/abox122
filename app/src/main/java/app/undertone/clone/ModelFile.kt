package app.undertone.clone

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import kotlin.concurrent.thread

/** The download gave up. What had arrived is kept. [blocked] means another way of getting the file is worth offering. */
class DownloadException(message: String, val blocked: Boolean = false) : IOException(message)

/**
 * A model that is only needed to learn a new voice, so it is fetched once, on request. By default the speaker encoder.
 *
 * They are large and phones lose their connection all the time, so a file arrives in pieces that are checked one by one. A
 * dropped connection, a closed app or a flat battery costs nothing that was already on the phone, and a damaged piece
 * costs only that piece.
 */
class ModelFile(dir: File, val link: String = LINK, val bytes: Long = BYTES, private val piece: Long = PIECE, private val sums: List<String> = SUMS.split(" "), name: String = "encoder/speaker.int8.onnx", private val nap: (Long) -> Unit = Thread::sleep) {
    val file = File(dir, name)
    private val part = File(file.path + ".part")
    val ready get() = file.length() == bytes
    /** How much is on the phone. */
    val have: Long get() = if (ready) bytes else part.length().coerceAtMost(bytes)
    @Volatile private var open: HttpURLConnection? = null

    /** What the download is doing: [have] of [bytes] at [speed] bytes a second, or waiting because of [trouble]. */
    data class Now(val have: Long, val bytes: Long, val speed: Float = 0f, val trouble: String? = null) {
        val secondsLeft get() = if (speed > 0) ((bytes - have) / speed).toInt() else null
    }

    /** Ends a transfer that may be stuck. */
    fun interrupt() { open?.let { c -> thread { runCatching { c.disconnect() } } } }

    /** Returns once the file is complete. Keeps trying through dropped connections, and waits as long as the phone is offline. */
    fun download(online: () -> Boolean, cancelled: () -> Boolean, tell: (Now) -> Unit) {
        if (ready) return
        file.parentFile!!.mkdirs(); trim(); room()
        var best = have; var tries = 0; var damaged = 0
        while (!ready) {
            if (cancelled()) return
            if (!online()) { tell(Now(have, bytes, trouble = "Waiting for the internet. It carries on by itself.")); nap(1000); continue }
            try {
                fetch(cancelled, tell)
                if (have == bytes && !part.renameTo(file)) throw IOException("Couldn't store the file.")
            } catch (e: IOException) {
                if (cancelled()) return
                room()
                if (e is Damaged && ++damaged >= 4) throw DownloadException("The file keeps arriving damaged. Something on this network may be changing it. Try another network.", true)
                if (have > best) { best = have; tries = 0 } else if (e !is Damaged) tries++
                if (!online()) continue
                if (tries >= TRIES) throw DownloadException(why(e), e is UnknownHostException || e is SSLException || e is NotTheFile)
                tell(Now(have, bytes, trouble = "The connection dropped. Trying again."))
                repeat(1 shl minOf(tries, 4)) { if (!cancelled()) nap(1000) }
            }
        }
    }

    /** Takes a copy the person fetched some other way. */
    fun adopt(from: InputStream, cancelled: () -> Boolean, tell: (Now) -> Unit) {
        file.parentFile!!.mkdirs(); val given = File(file.path + ".given")
        try {
            var n = 0L; val sum = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 16); var right = true
            given.outputStream().use { o ->
                while (right && n < bytes && !cancelled()) {
                    val k = from.read(b, 0, minOf(b.size.toLong(), piece - n % piece, bytes - n).toInt()); if (k < 0) break
                    o.write(b, 0, k); sum.update(b, 0, k); n += k
                    if (n % piece == 0L || n == bytes) { right = hex(sum) == sums[((n - 1) / piece).toInt()]; tell(Now(n, bytes)) }
                }
            }
            if (cancelled()) return
            if (!right || n != bytes) throw DownloadException("That isn't the right file. It's called speaker.int8.onnx and is ${bytes / 1_000_000} MB.", true)
            if (!given.renameTo(file)) throw IOException("Couldn't store the file.")
            part.delete()
        } finally { given.delete() }
    }

    private class Damaged : IOException("damaged")
    private class NotTheFile : IOException("not the file")
    private class Busy(val code: Int) : IOException("busy")

    private fun why(e: IOException) = when (e) {
        is UnknownHostException -> "The phone is online, but this network won't open huggingface.co, where the file is kept. An ad blocker, VPN, private DNS or a school network can do that. Try mobile data or another Wi-Fi, or get the file with your browser."
        is SSLException -> "The connection to huggingface.co isn't safe, so Undertone stopped. Check the phone's date and time, then try another network."
        is NotTheFile -> "This network answered with something other than the file. If it's a public Wi-Fi, sign in to it first."
        is Busy -> "The download server is busy (error ${e.code}). Try again in a few minutes."
        is SocketTimeoutException -> "The download server doesn't answer. Try again, or try another network."
        else -> "The connection keeps dropping. Try again, or try another network."
    }
    private fun room() { val need = bytes - have + 60_000_000; if (file.parentFile!!.usableSpace < need) throw DownloadException("Not enough free space. Cloning needs ${need / 1_000_000} MB more.") }

    /** Checks what an earlier run left behind and drops only what is damaged. */
    private fun trim() {
        if (part.length() > bytes) part.delete()
        var good = 0L; val b = ByteArray(1 shl 16); val sum = MessageDigest.getInstance("SHA-256")
        if (part.length() >= minOf(piece, bytes)) part.inputStream().use { i ->
            while (good < bytes) {
                val size = minOf(piece, bytes - good); if (good + size > part.length()) return
                var k = 0L; while (k < size) { val n = i.read(b, 0, minOf(b.size.toLong(), size - k).toInt()); if (n < 0) break; sum.update(b, 0, n); k += n }
                if (hex(sum) != sums[(good / piece).toInt()]) break
                good += size
            }
        } else return
        if (good < part.length()) RandomAccessFile(part, "rw").use { it.setLength(good) }
    }

    private fun fetch(cancelled: () -> Boolean, tell: (Now) -> Unit) {
        var at = part.length(); if (at >= bytes) return
        val c = URL(link).openConnection() as HttpURLConnection; open = c
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000; c.setRequestProperty("Accept-Encoding", "identity")
            if (at > 0) c.setRequestProperty("Range", "bytes=$at-")
            val code = c.responseCode
            if (code == 429 || code >= 500) throw Busy(code)
            if (code != 200 && code != 206) throw NotTheFile()
            // Some networks drop the range and send everything again. Then what is already here is read past, not thrown away.
            val from = if (code == 206) at else 0L
            if (c.contentLengthLong >= 0 && c.contentLengthLong != bytes - from) throw NotTheFile()
            c.inputStream.use { i -> RandomAccessFile(part, "rw").use { o ->
                val b = ByteArray(1 shl 16); var skip = at - from
                while (skip > 0) { if (cancelled()) return; val n = i.read(b, 0, minOf(b.size.toLong(), skip).toInt()); if (n < 0) throw IOException("ended early"); skip -= n }
                val sum = MessageDigest.getInstance("SHA-256"); var back = at / piece * piece; o.seek(back)
                while (back < at) { val n = o.read(b, 0, minOf(b.size.toLong(), at - back).toInt()); sum.update(b, 0, n); back += n }
                var speed = 0f; var mark = System.nanoTime(); var since = 0L; tell(Now(at, bytes))
                while (at < bytes) {
                    if (cancelled()) return
                    val n = i.read(b, 0, minOf(b.size.toLong(), piece - at % piece, bytes - at).toInt()); if (n < 0) throw IOException("ended early")
                    o.write(b, 0, n); sum.update(b, 0, n); at += n; since += n
                    if (at % piece == 0L || at == bytes) { val k = (at - 1) / piece; if (hex(sum) != sums[k.toInt()]) { o.setLength(k * piece); throw Damaged() }; o.fd.sync() }
                    val dt = (System.nanoTime() - mark) / 1e9f
                    if (dt > .5f) { val v = since / dt; speed = if (speed == 0f) v else speed + (v - speed) * .25f; mark = System.nanoTime(); since = 0; tell(Now(at, bytes, speed)) }
                }
            } }
        } finally { open = null; c.disconnect() }
    }
    /** Also resets [d] for the next piece. */
    private fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

    companion object {
        const val BYTES = 387_106_790L
        const val PIECE = 16L * 1024 * 1024
        const val TRIES = 6
        const val LINK = "https://huggingface.co/kiarina/MeanVC2-ONNX/resolve/2db97430c6e315a819daa30e255e14615205a3d1/speaker/speaker.int8.onnx"
        /** SHA-256 of each piece. */
        private const val SUMS =
            "c0b12b7068ba10cf20f1394679f3c9106bafe2c89bb30b8a4f6fb3f03ae49f9d bed2b42de69d1d65e8db796059c8ca9886f4a19963c9e90d78b8b9b507d18e6d " +
            "1c92c7da731408442d5ee2ca74a26275e5ba39c0b67a70b251dcc440aed5ff73 3c877cbd1ec082c8123cb55c25467afcfc8b4247f3c8d2b5fcd564a0a7493ae6 " +
            "9922925c4d96b9be88f995ef24a09463f7f8c9cbd73e6c415973b5c8d57be1ab 11f9749d990f6bd4b46b9ee1dbfa9e7066c4c0ed04077f02b9ef323009c5bec9 " +
            "eb1800021501f480d340ddc3384268198ae92575a25e566334ac1426fe212d88 7bb22eed5ad749efa6e9efee78340d4a25543935d3a193fa4d1ba560ebf7c23a " +
            "eed35fc007b2b1d076d64ecc55bda4c4c5a7d1534bf7b4186508eaee375ca1f5 49d93be5444d0700b8ba9bb8e8f88b181d0ba544673677616b3bba5d3180d3a4 " +
            "f35be53f238cd37dbab7a2db138cb5b314d37463b24768edcfceeecd78dff7ed 2c841a50b05456aa3a6335870b5ae6833c803001e44468145df3d6ecd33bcc9f " +
            "512a06ddfc91678cedc700a8d5223a8b353f4130cd1b96c599812175d03603b9 4ec55a396396f8701216633ec69518dff1d51f962abe232e2ebb4bc2b975f6ca " +
            "88f32b5e60658c2b83532f379961a85e3a7f7795c31e9aeb7110adf6d21f0525 e26f7ac489ab709e72ec2334531c89979b40521755802e67ad780ec22fc4089d " +
            "12f7b170ec9fec4f584b7e676edd11d2d8174fef0805e4b455b0ba683deaa7c5 1dbf087ba5255cf3cec2db0dbe3346e5ec054be9a863a863cb188ce25f37b587 " +
            "a0053782cb43c8cf7fbe79259b36146619e4ffded5e426f1349df3ce774b9964 65174cf5eb11781ab56fc2e32e36eb912712b281beabf05e96a65181b5bc9db3 " +
            "de53b1f43810bf282f627d931be2db9d39ac4fa877d8b424c19d4e1f2394d890 ddce3193d63a3d777c526d9c515ea8778ca4870422eaf9fa53b64f218f61d2b5 " +
            "d2179d277e5d3cc0be7be2133aced64bc3f3fe8512f97b021e7cd21f63c9d452 73d70ff805316c65665844ba7ac93e1c9fb19d273abfc43f5666ccbf0ccf11b2"
    }
}
