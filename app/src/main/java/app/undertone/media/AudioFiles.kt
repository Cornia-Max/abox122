package app.undertone.media

import android.content.Context
import android.media.*
import android.net.Uri
import app.undertone.engine.Resampler
import app.undertone.engine.SAMPLE_RATE
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun toPcm16(x: FloatArray): ByteArray {
    val b = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (v in x) b.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
    return b.array()
}
fun fromPcm16(b: ByteArray, bytes: Int = b.size): FloatArray {
    val s = ByteBuffer.wrap(b, 0, bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return FloatArray(s.remaining()) { s.get(it) / 32768f }
}

/** A long recording kept on disk as 16 kHz mono PCM, so an hour-long clip never has to fit in memory. */
class PcmFile(val file: File) {
    val samples get() = (file.length() / 2).toInt()
    val seconds get() = samples / SAMPLE_RATE
    fun read(from: Int, count: Int): FloatArray = RandomAccessFile(file, "r").use { f ->
        val n = count.coerceAtMost(samples - from).coerceAtLeast(0); val b = ByteArray(n * 2)
        f.seek(from * 2L); f.readFully(b); fromPcm16(b)
    }
}

/** What is inside a file the user picked. */
class MediaInfo(val seconds: Int, val videoType: String?)

private inline fun <T> extractor(context: Context, uri: Uri, use: (MediaExtractor) -> T): T {
    val ex = MediaExtractor()
    try {
        try { ex.setDataSource(context, uri, null) } catch (e: SecurityException) { throw IOException("The other app didn't let Undertone read that file. Save it to your phone, then use Choose a file.") } catch (e: Exception) { throw IOException("This phone can't open that file. It may be damaged, protected, or not a sound or video file.") }
        return use(ex)
    } finally { ex.release() }
}
internal fun MediaExtractor.find(kind: String) = (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(kind) }
private fun MediaFormat.long(key: String) = if (containsKey(key)) getLong(key) else 0L

fun probe(context: Context, uri: Uri): MediaInfo = extractor(context, uri) { ex ->
    val audio = ex.find("audio/") ?: throw IOException("There's no sound in this file.")
    val video = ex.find("video/")?.let(ex::getTrackFormat)
    val us = maxOf(ex.getTrackFormat(audio).long(MediaFormat.KEY_DURATION), video?.long(MediaFormat.KEY_DURATION) ?: 0)
    MediaInfo((us / 1_000_000).toInt(), video?.getString(MediaFormat.KEY_MIME))
}

/**
 * Decodes the sound of any audio or video file the phone can play into 16 kHz mono on disk.
 * Late starts and gaps in the sound track become silence, so the result stays in step with the picture.
 */
fun decode(context: Context, uri: Uri, out: File, maxSeconds: Int, progress: (Float) -> Unit): PcmFile = extractor(context, uri) { ex ->
    val track = ex.find("audio/") ?: throw IOException("There's no sound in this file.")
    ex.selectTrack(track)
    val format = ex.getTrackFormat(track)
    val total = (format.long(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: Long.MAX_VALUE).coerceAtMost(maxSeconds * 1_000_000L)
    val codec = try { MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!) } catch (e: Exception) { throw IOException("This phone has no decoder for that kind of sound. Try an MP3, M4A or MP4 version.") }
    try {
        codec.configure(format, null, null, 0); codec.start()
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT); var float = false
        var resampler = Resampler(rate, SAMPLE_RATE)
        val info = MediaCodec.BufferInfo(); var ended = false; var written = 0L; var heard = false
        out.outputStream().buffered(1 shl 16).use { sink ->
            while (true) {
                if (!ended) codec.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { i ->
                    val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0 || ex.sampleTime > total) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); ended = true }
                    else { codec.queueInputBuffer(i, 0, n, ex.sampleTime.coerceAtLeast(0), 0); progress((ex.sampleTime / total.toFloat()).coerceIn(0f, 1f)); ex.advance() }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    val r = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    if (r != rate) { rate = r; resampler = Resampler(rate, SAMPLE_RATE) }
                } else if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN).apply { position(info.offset); limit(info.offset + info.size) }
                    val mono = if (float) b.asFloatBuffer().let { s -> FloatArray(s.remaining() / channels) { i -> var v = 0f; repeat(channels) { c -> v += s.get(i * channels + c) }; v / channels } }
                    else b.asShortBuffer().let { s -> FloatArray(s.remaining() / channels) { i -> var v = 0f; repeat(channels) { c -> v += s.get(i * channels + c) }; v / channels / 32768f } }
                    if (mono.isNotEmpty()) {
                        heard = true
                        val missing = info.presentationTimeUs.coerceAtMost(total) * SAMPLE_RATE / 1_000_000 - written
                        if (missing > SAMPLE_RATE / 10) { var left = missing; while (left > 0) { val n = minOf(left, 8192L).toInt(); sink.write(ByteArray(n * 2)); left -= n }; written += missing }
                        val y = resampler.push(mono); sink.write(toPcm16(y)); written += y.size
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
        if (!heard) throw IOException("There's no sound in this file.")
    } finally { runCatching { codec.stop() }; codec.release() }
    PcmFile(out)
}

/** Reads a plain 16-bit mono WAV that ships with the app. */
fun readWav(s: InputStream): FloatArray = s.use { fromPcm16(it.readBytes().let { b -> b.copyOfRange(44, b.size) }) }

/**
 * Streams converted speech into a file: AAC in MP4, which every chat app accepts, or Opus in WebM to go with WebM video.
 * AAC encoders put two frames of run-in before the first sound. Those are dropped and the clock moved back, so speech
 * stays on the speaker's lips; at 48 kHz any difference between phones' encoders is too short to notice.
 */
class SoundWriter(file: File, webm: Boolean = false) : AutoCloseable {
    private val type = if (webm) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC
    private val codec = MediaCodec.createEncoderByType(type)
    private val muxer = MediaMuxer(file.path, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val up = Resampler(SAMPLE_RATE, RATE); private val runIn = if (webm) 0 else 2
    private val info = MediaCodec.BufferInfo(); private var track = -1; private var samples = 0L; private var frames = 0L; private var ended = false
    init {
        codec.configure(MediaFormat.createAudioFormat(type, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000); if (!webm) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }
    fun write(x: FloatArray) { val b = toPcm16(up.push(x)); var at = 0; while (at < b.size) { val n = minOf(8192, b.size - at); feed(b, at, n, 0); at += n } }
    private fun feed(b: ByteArray, at: Int, n: Int, flags: Int) {
        while (true) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) { codec.getInputBuffer(i)!!.apply { clear(); put(b, at, n) }; codec.queueInputBuffer(i, 0, n, samples * 1_000_000 / RATE, flags); samples += n / 2; drain(false); return }
            drain(false)
        }
    }
    private fun drain(all: Boolean) {
        while (!ended) {
            val o = codec.dequeueOutputBuffer(info, if (all) 10_000 else 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start() }
            else if (o >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && frames++ >= runIn) {
                    if (runIn > 0) info.presentationTimeUs = (frames - 1 - runIn) * AAC_FRAME * 1_000_000 / RATE
                    muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true // may arrive during a quick drain
            } else if (!all) return
        }
    }
    /** A little silence pushes the last words through the encoder. */
    override fun close() { try { write(FloatArray(SAMPLE_RATE / 12)); feed(ByteArray(0), 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); drain(true); muxer.stop() } finally { codec.release(); muxer.release() } }
    private companion object { const val RATE = 48_000; const val AAC_FRAME = 1024L }
}
