package app.undertone.live

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.media.*
import android.net.Uri
import android.os.SystemClock
import app.undertone.App
import app.undertone.data.ClipStore
import app.undertone.data.Preview
import app.undertone.data.Voice
import app.undertone.engine.*
import app.undertone.media.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** Turns files and recordings into another voice, and plays things back. A video comes back as the same video. */
class Studio(private val app: App) {
    /** A clip waiting to be converted. [before] is its picture; [after] fills in from the left as the new voice is made. */
    class Source(val name: String, val seconds: Int, val uri: Uri?, val videoType: String?, val frame: Bitmap?, val before: Picture, val after: ByteArray = ByteArray(before.data.size))
    data class State(val recording: Boolean = false, val seconds: Int = 0, val level: Float = 0f, val reading: Float? = null, val source: Source? = null, val converting: Float? = null, val done: File? = null,
                     /** When converting began, in [SystemClock.elapsedRealtime] time. */ val began: Long = 0,
                     val playing: String? = null, val loading: String? = null, val note: String? = null) { val busy get() = reading != null || converting != null }
    internal val _state = MutableStateFlow(State()); val state: StateFlow<State> = _state
    private val pcm = File(app.cacheDir, "studio.pcm")
    private var player: AudioTrack? = null; private var job: Job? = null; private var work: Job? = null
    @Volatile private var capturing = false

    fun clearNote() = _state.update { it.copy(note = null) }
    fun discard() {
        val w = work; w?.cancel(); _state.update { it.copy(source = null, reading = null, converting = null) }
        app.scope.launch { w?.join(); if (state.value.run { source == null && !busy && !recording }) pcm.delete() }
    }

    /** Records 16 kHz mono to [to]. Used here and by voice cloning. */
    @SuppressLint("MissingPermission")
    fun capture(to: File, onTick: (Int, Float) -> Unit, onDone: (String?) -> Unit) {
        capturing = true
        thread {
            var error: String? = null
            runCatching {
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 32_000)
                check(mic.state == AudioRecord.STATE_INITIALIZED) { "The microphone is busy. Close other apps that are using it, then try again." }
                mic.startRecording(); val b = ByteArray(3200); var total = 0L
                try { to.outputStream().use { o -> while (capturing && total < 32_000L * MAX_SECONDS) { val n = mic.read(b, 0, b.size); if (n <= 0) break; o.write(b, 0, n); total += n; onTick((total / 32_000).toInt(), rms(fromPcm16(b, n)).coerceAtMost(.2f) / .2f) } } } finally { mic.stop(); mic.release() }
            }.onFailure { error = it.message }
            capturing = false; app.scope.launch { onDone(error) }
        }
    }
    fun stopCapture() { capturing = false }

    fun record() {
        stopPlaying(); _state.update { it.copy(recording = true, seconds = 0, source = null, note = null) }
        capture(pcm, { s, l -> _state.update { it.copy(seconds = s, level = l) } }) { e ->
            val f = PcmFile(pcm); val s = if (e == null && f.samples > SAMPLE_RATE) Source("Recording", f.seconds, null, null, null, Sonagram.overview(f.samples, WIDTH, f::read)) else null
            _state.update { it.copy(recording = false, level = 0f, source = s, note = e ?: if (s == null) "That was too short. Record for at least a second." else null) }
        }
    }

    fun load(uri: Uri, name: String) {
        if (state.value.busy) return
        stopPlaying(); _state.update { it.copy(reading = 0f, source = null, note = null, done = null) }; app.keepGoing()
        val earlier = work
        work = app.scope.launch {
            earlier?.cancelAndJoin() // two readers must never share the scratch file
            val r = withContext(Dispatchers.IO) { runCatching {
                val info = probe(app, uri)
                if (info.seconds > MAX_SECONDS) throw IOException("That file is longer than an hour. Trim it first, then try again.")
                val f = decode(app, uri, pcm, MAX_SECONDS) { p -> ensureActive(); _state.update { it.copy(reading = p) } }
                if (f.samples < SAMPLE_RATE / 2) throw IOException("That clip is too short to convert.")
                Source(name, f.seconds, uri, info.videoType, if (info.videoType != null) frame { it.setDataSource(app, uri) } else null, Sonagram.overview(f.samples, WIDTH, f::read))
            } }
            if (!isActive) return@launch
            _state.update { s -> r.fold({ s.copy(reading = null, source = it) }, { s.copy(reading = null, note = it.message ?: "That file couldn't be read.") }) }
        }
    }

    fun convert(v: Voice) {
        val src = state.value.source ?: return
        if (state.value.busy) return
        stopPlaying(); src.after.fill(0); _state.update { it.copy(converting = 0f, note = null, done = null, began = SystemClock.elapsedRealtime()) }; app.keepGoing()
        work = app.scope.launch {
            val box = src.videoType?.let(::containerFor)
            val sound = File(app.cacheDir, "sound." + (if (box == "webm") "webm" else "m4a"))
            val out = app.clips.newFile(src.name, v.name, box ?: "m4a")
            var kept = false
            try {
                val r = withContext(Dispatchers.Default) { runCatching {
                    SoundWriter(sound, box == "webm").use { w -> speak(v, src, w) { p -> _state.update { it.copy(converting = p * (if (box != null) .96f else 1f)) } } }
                    if (box != null) joinSound(app, src.uri!!, sound, out) { p -> ensureActive(); _state.update { it.copy(converting = .96f + .04f * p) } } else sound.copyTo(out)
                    app.clips.refresh()
                } }
                kept = r.isSuccess
                _state.update { it.copy(converting = null, done = if (r.isSuccess) out else null, source = if (r.isSuccess) null else src, note = when {
                    r.isFailure -> "That didn't work: ${r.exceptionOrNull()?.message ?: "unknown problem"}. Your original file is untouched."
                    src.videoType != null && box == null -> "Android can't rebuild this kind of video, so you got the sound on its own."
                    else -> null
                }) }
            } finally { sound.delete(); if (kept) pcm.delete() else out.delete() }
        }
    }
    private fun CoroutineScope.speak(v: Voice, src: Source, w: SoundWriter, progress: (Float) -> Unit) {
        val f = PcmFile(pcm); val c = app.engine.chain(v, 3); val s = Sonagram(); var at = 0; var made = 0; var column = 0; var recent = FloatArray(0)
        while (made < f.samples) {
            ensureActive()
            val y = c.push(f.read(minOf(at, f.samples), CHUNK).copyOf(CHUNK)); at += CHUNK
            val n = minOf(f.samples - made, y.size); if (n == 0) continue
            w.write(y.copyOf(n))
            // Each column of the picture needs a whole window of sound, which may straddle two chunks.
            recent = recent.copyOfRange((recent.size - Sonagram.WINDOW).coerceAtLeast(0), recent.size) + y.copyOf(n); val end = made + n; val base = end - recent.size
            while (column < WIDTH) {
                val p = (column * f.samples.toLong() / WIDTH).toInt(); if (p + Sonagram.WINDOW > end && end < f.samples) break
                s.column(recent, (p - base).coerceIn(0, (recent.size - Sonagram.WINDOW).coerceAtLeast(0)), src.after, column); column++
            }
            made += n; progress(made / f.samples.toFloat())
        }
    }

    fun preview(v: Voice) = toggle(v.id) { app.previews.make(v)?.audio }
    fun preview(key: String, p: Preview) = toggle(key) { p.audio }
    fun playCleaned() = toggle("cleaned") { withContext(Dispatchers.IO) { app.clone.cleaned() } }
    fun playSource() = toggle("source") { withContext(Dispatchers.IO) { PcmFile(pcm).let { it.read(0, minOf(it.samples, SAMPLE_RATE * 600)) } } }
    fun play(c: ClipStore.Clip) = toggle(c.file.path) { pcm(c) }
    suspend fun pcm(c: ClipStore.Clip) = withContext(Dispatchers.IO) { runCatching { val t = File.createTempFile("play", ".pcm", app.cacheDir); try { decode(app, Uri.fromFile(c.file), t, MAX_SECONDS) {}.let { it.read(0, it.samples) } } finally { t.delete() } }.getOrNull() }

    fun toggle(key: String, audio: suspend () -> FloatArray?) {
        if (state.value.playing == key) return stopPlaying()
        stopPlaying(); _state.update { it.copy(loading = key) }
        job = app.scope.launch { val x = audio(); if (x != null) play(key, x) else _state.update { it.copy(loading = null, note = "That couldn't be played. Try again.") } }
    }
    private fun play(key: String, x: FloatArray) {
        val t = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(32_000).build()
        player = t; _state.update { it.copy(playing = key, loading = null) }; t.play()
        thread {
            var at = 0
            while (at < x.size && player === t) { val n = t.write(x, at, minOf(3200, x.size - at), AudioTrack.WRITE_BLOCKING); if (n <= 0) break; at += n }
            if (player === t) { runCatching { t.stop() }; Thread.sleep(500); app.scope.launch { if (player === t) stopPlaying() } }
            Thread.sleep(700); t.release()
        }
    }
    fun stopPlaying() { job?.cancel(); player?.let { p -> player = null; runCatching { p.pause(); p.flush() } }; _state.update { it.copy(playing = null, loading = null) } }
    companion object { const val MAX_SECONDS = 3600; const val WIDTH = 320 }
}
