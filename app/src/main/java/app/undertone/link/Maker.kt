package app.undertone.link

import com.android.apksig.ApkSigner
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Makes a voice-ready copy of an app out of the files Android installed it from. The originals are only read. */
class Maker(private val guest: ByteArray, private val signer: ApkSigner.SignerConfig, private val api: Int) {
    class CantChange(message: String) : IOException(message)

    /** [apks] starts with the main one; the rest are the parts Google Play delivers for this phone. */
    fun make(apks: List<File>, to: File, progress: (Float) -> Unit): List<File> {
        val total = apks.sumOf { it.length() }.coerceAtLeast(1) * 2f; var done = 0f
        fun step(bytes: Long) { done += bytes; progress((done / total).coerceAtMost(1f)) }

        val rewrite = Rewrite()
        for (apk in apks) { ZipFile(apk).use { z -> for (name in codeFiles(z)) rewrite.look(z.getInputStream(z.getEntry(name)).use { it.readBytes() }) }; step(apk.length()) }
        if (rewrite.guarded) throw CantChange("This app is locked by Google Play and closes itself if anything is changed.")
        if (rewrite.reads == 0) throw CantChange("This app doesn't read the microphone in a way Undertone can reach.")

        to.deleteRecursively(); to.mkdirs()
        val code = rewrite.write(guest, api)
        return apks.mapIndexed { i, apk ->
            val out = File(to, "$i.apk")
            if (i == 0) { val t = File(to, "unsigned.apk"); try { addCode(apk, t, code); sign(t, out) } finally { t.delete() } } else sign(apk, out)
            step(apk.length()); out
        }
    }

    /** Copies [from] with [code] as its first code file. The others move up one place. */
    private fun addCode(from: File, to: File, code: ByteArray) = ZipFile(from).use { z ->
        val last = codeFiles(z).size + 1
        ZipOutputStream(to.outputStream().buffered(1 shl 16)).use { out ->
            out.setLevel(Deflater.BEST_SPEED)
            fun stored(name: String, size: Long, crc: Long) = ZipEntry(name).apply { method = ZipEntry.STORED; this.size = size; compressedSize = size; this.crc = crc; time = 0 }
            out.putNextEntry(stored("classes.dex", code.size.toLong(), CRC32().apply { update(code) }.value)); out.write(code); out.closeEntry()
            for (e in z.entries()) {
                if (e.isDirectory || SIGNATURE.matches(e.name)) continue
                val name = if (e.name == "classes.dex") "classes$last.dex" else e.name
                // Android maps some files straight from the package, so what was stored plain must stay plain.
                out.putNextEntry(if (e.method == ZipEntry.STORED) stored(name, e.size, e.crc) else ZipEntry(name).apply { time = 0 })
                z.getInputStream(e).use { it.copyTo(out, 1 shl 16) }; out.closeEntry()
            }
        }
    }
    private fun sign(from: File, to: File) = ApkSigner.Builder(listOf(signer)).setInputApk(from).setOutputApk(to).setMinSdkVersion(26)
        .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true).setV4SigningEnabled(false).setCreatedBy("Undertone").build().sign()

    private fun codeFiles(z: ZipFile) = generateSequence(1) { it + 1 }.map { if (it == 1) "classes.dex" else "classes$it.dex" }.takeWhile { z.getEntry(it) != null }.toList()
    private companion object { val SIGNATURE = Regex("META-INF/([^/]+\\.(SF|RSA|DSA|EC)|MANIFEST\\.MF)|stamp-cert-sha256", RegexOption.IGNORE_CASE) }
}
