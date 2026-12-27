package app.undertone.media

import android.content.Context
import android.graphics.Bitmap
import android.media.*
import android.net.Uri
import android.os.Build
import java.io.File
import java.nio.ByteBuffer

/** The container that can hold a video track untouched next to the new sound, or null if Android can't write one. */
fun containerFor(videoType: String): String? = when (videoType) {
    "video/avc", "video/hevc", "video/mp4v-es", "video/3gpp" -> "mp4"
    "video/av01" -> if (Build.VERSION.SDK_INT >= 34) "mp4" else null
    "video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9" -> if (Build.VERSION.SDK_INT >= 29) "webm" else null
    else -> null
}

/** Copies the picture from [video] and the sound from [sound] into [out]. The picture isn't re-encoded, so it loses nothing. */
fun joinSound(context: Context, video: Uri, sound: File, out: File, progress: (Float) -> Unit) {
    val picture = MediaExtractor(); val voice = MediaExtractor()
    val muxer = MediaMuxer(out.path, if (out.extension == "webm") MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
        picture.setDataSource(context, video, null); voice.setDataSource(sound.path)
        val from = arrayOf(picture, voice); val formats = arrayOf(picture.find("video/")!!, voice.find("audio/")!!).mapIndexed { i, t -> from[i].selectTrack(t); from[i].getTrackFormat(t) }
        val rotation = formats[0].let { if (it.containsKey(MediaFormat.KEY_ROTATION)) it.getInteger(MediaFormat.KEY_ROTATION) else 0 }
        if (out.extension == "mp4") muxer.setOrientationHint(rotation)
        val to = formats.map(muxer::addTrack); muxer.start()
        val size = formats.maxOf { if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0 }
        val b = ByteBuffer.allocateDirect(size.coerceAtLeast(4 shl 20)); val info = MediaCodec.BufferInfo()
        val length = if (formats[0].containsKey(MediaFormat.KEY_DURATION)) formats[0].getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1) else 1
        while (true) {
            val i = from.indices.filter { from[it].sampleTime >= 0 }.minByOrNull { from[it].sampleTime } ?: break
            val n = from[i].readSampleData(b, 0); if (n < 0) break
            info.set(0, n, from[i].sampleTime, if (from[i].sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(to[i], b, info)
            if (i == 0) progress((info.presentationTimeUs / length.toFloat()).coerceIn(0f, 1f))
            from[i].advance()
        }
        muxer.stop()
    } finally { muxer.release(); picture.release(); voice.release() }
}

fun frame(open: (MediaMetadataRetriever) -> Unit): Bitmap? = MediaMetadataRetriever().let { r ->
    try { open(r); if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320) else r.getFrameAtTime(1_000_000) } catch (e: Exception) { null } finally { runCatching { r.release() } }
}
