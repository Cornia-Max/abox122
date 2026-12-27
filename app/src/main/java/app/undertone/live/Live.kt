package app.undertone.live

import android.annotation.SuppressLint
import android.content.Intent
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import app.undertone.App
import app.undertone.media.SoundWriter
import app.undertone.data.Voice
import app.undertone.engine.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The live path: microphone -> voice chain -> headphones, call and recording. */
class Live(private val app: App) {
    enum class Phase { Off, Starting, On }
    data class State(val phase: Phase = Phase.Off, val voiceId: String, val muted: Boolean = false, val monitor: Boolean = false, val recording: Boolean = false,
                     val level: Float = 0f, val delayMs: Int = 0, val load: Float = 0f, val note: String? = null)
    internal val _state = MutableStateFlow(State(voiceId = app.voices[app.settings.voice].id))
    val state: StateFlow<State> = _state

    /** What went in and what came out, for the screen. */
    val scope = Scope()
    /** Receives converted 16 kHz audio while a call is open. */
    @Volatile var callSink: ((FloatArray) -> Unit)? = null
    @Volatile private var chain: VoiceChain? = null
    @Volatile private var run = 0
    @Volatile private var recorder: SoundWriter? = null
    private val recorderLock = Any()
    private val injected = FloatQueue()

    fun choose(v: Voice) {
        app.settings.voice = v.id; _state.update { it.copy(voiceId = v.id) }
        chain?.let { c -> thread { c.timbre = app.engine.timbre(v) } }
    }
    fun next() { val l = app.voices.voices.value; choose(l[(l.indexOfFirst { it.id == state.value.voiceId } + 1) % l.size]) }
    fun retune() { chain?.let(app.engine::apply) }
    fun mute(on: Boolean) = _state.update { it.copy(muted = on) }
    fun monitor(on: Boolean) = _state.update { it.copy(monitor = on) }
    /** Plays a finished clip to whoever is listening, mixed with the live voice. */
    fun inject(x: FloatArray) = synchronized(injected) { injected.add(x) }

    fun record(on: Boolean) = synchronized(recorderLock) {
        if (on && recorder == null) recorder = SoundWriter(app.clips.newFile("Live", app.voices[state.value.voiceId].name, "m4a"))
        else if (!on) recorder?.let { r -> recorder = null; thread { runCatching { r.close() }; app.clips.refresh() } }
        _state.update { it.copy(recording = recorder != null) }
    }

    fun start() {
        if (state.value.phase != Phase.Off) return
        _state.update { it.copy(phase = Phase.Starting, note = null) }
        app.startForegroundService(Intent(app, LiveService::class.java))
    }
    fun stop() { run++; app.stopService(Intent(app, LiveService::class.java)) }

    internal fun failed(why: String) = _state.update { it.copy(phase = Phase.Off, note = why) }

    /** Called by the service once it is in the foreground, which Android requires before the microphone opens. */
    internal fun begin() {
        val id = ++run
        thread(name = "undertone-live") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val error = runCatching { loop(id) }.exceptionOrNull()
            chain = null; record(false); synchronized(injected) { injected.clear() }
            _state.update { it.copy(phase = Phase.Off, level = 0f, note = error?.let { e -> e.message ?: "The live voice stopped unexpectedly." } ?: it.note) }
            if (error != null) app.stopService(Intent(app, LiveService::class.java))
        }
    }

    @SuppressLint("MissingPermission")
    private fun loop(id: Int) {
        val c = app.engine.chain(app.voices[state.value.voiceId]); chain = c
        repeat(3) { c.push(FloatArray(CHUNK)) } // the first runs are slow; get them out of the way before the mic opens
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        check(mic.state == AudioRecord.STATE_INITIALIZED) { "The microphone is busy. Close other apps that are using it, then try again." }
        val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } else null
        val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } else null
        val queue = ArrayBlockingQueue<FloatArray>(6); var dropped = 0
        var speaker: AudioTrack? = null
        mic.startRecording()
        val reader = thread(name = "undertone-mic") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val s = ShortArray(CHUNK)
            while (run == id) {
                var n = 0; while (n < CHUNK && run == id) { val r = mic.read(s, n, CHUNK - n); if (r <= 0) break; n += r }
                if (n < CHUNK) break
                if (!queue.offer(FloatArray(CHUNK) { s[it] / 32768f })) { queue.poll(); dropped++ }
            }
        }
        try {
            scope.clear(); _state.update { it.copy(phase = Phase.On) }
            var fed = 0L; var made = 0L; var load = 0f; var late = 0
            while (run == id) {
                val x = queue.poll(500, TimeUnit.MILLISECONDS) ?: if (reader.isAlive) continue else error("The microphone was taken by another app.")
                val s = state.value
                val t0 = System.nanoTime()
                val y = c.push(if (s.muted) FloatArray(CHUNK) else x)
                val took = (System.nanoTime() - t0) / 1e6f
                synchronized(injected) { if (injected.size > 0 && y.isNotEmpty()) { val m = injected.take(minOf(injected.size, y.size)); for (i in m.indices) y[i] = (y[i] + m[i]).coerceIn(-1f, 1f) } }
                fed += x.size; made += y.size; load += (took / 160f - load) * .1f
                scope.push(if (s.muted) FloatArray(CHUNK) else x, y)
                callSink?.invoke(y)
                synchronized(recorderLock) { recorder?.write(y) }
                if (s.monitor) (speaker ?: track().also { speaker = it }).write(y, 0, y.size, AudioTrack.WRITE_NON_BLOCKING)
                else speaker?.let { it.release(); speaker = null }
                late = if (dropped > 0) { dropped = 0; 40 } else late - 1
                _state.update { it.copy(level = rms(y).coerceAtMost(.35f) / .35f, load = load, delayMs = ((fed - made) / 16 + took + queue.size * 160).toInt(),
                    note = if (late > 0) "This phone is falling behind. Open Tune and run the speed test." else null) }
            }
        } finally {
            runCatching { mic.stop() }; reader.join(1000); mic.release(); echo?.release(); noise?.release(); speaker?.release()
        }
    }

    private fun track() = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(CHUNK * 4 * 3).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build().apply { write(FloatArray(CHUNK / 2), 0, CHUNK / 2, AudioTrack.WRITE_NON_BLOCKING); play() }
}
