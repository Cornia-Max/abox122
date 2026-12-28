package app.undertone.live

import android.annotation.SuppressLint
import android.content.Intent
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import app.undertone.App
import app.undertone.media.SoundWriter
import app.undertone.data.Voice
import app.undertone.engine.*
import app.undertone.link.Relay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Where the live sound comes from and, for another app's microphone, where it goes back to. */
interface Feed : AutoCloseable {
    /** The next [CHUNK] samples. Null when there is no more to come. */
    fun next(open: () -> Boolean): FloatArray?
    fun put(y: FloatArray)
    /** Chunks not yet picked up. */
    val waiting: Int
    /** True once after sound had to be thrown away. */
    fun behind(): Boolean
}

/** Another app that is using the microphone through Undertone. */
data class Guest(val id: String, val name: String)

/** The live path: microphone -> voice chain -> headphones, call and recording. The microphone is this phone's, or the one another app is reading. */
class Live(private val app: App) {
    enum class Phase { Off, Starting, On }
    data class State(val phase: Phase = Phase.Off, val voiceId: String, val muted: Boolean = false, val monitor: Boolean = false, val recording: Boolean = false,
                     val level: Float = 0f, val delayMs: Int = 0, val load: Float = 0f, val note: String? = null,
                     /** The app whose microphone is being changed, or was found to be open while [Settings.inApps] is off. */
                     val guest: Guest? = null, val inApps: Boolean = true,
                     /** When it went live, in [SystemClock.elapsedRealtime] time. */
                     val since: Long = 0)
    internal val _state = MutableStateFlow(State(voiceId = app.voices[app.settings.voice].id, inApps = app.settings.inApps))
    val state: StateFlow<State> = _state

    /** What went in and what came out, for the screen. */
    val scope = Scope()
    /** Receives converted 16 kHz audio while a call is open. */
    @Volatile var callSink: ((FloatArray) -> Unit)? = null
    @Volatile private var chain: VoiceChain? = null
    @Volatile private var run = 0
    @Volatile private var relay: Relay? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var guestSeen = 0L
    @Volatile private var recorder: SoundWriter? = null
    private val recorderLock = Any()
    private val injected = FloatQueue()
    /** Tests put something quick here. The voices are far slower than real time on an emulator. */
    internal var standIn: ((FloatArray) -> FloatArray)? = null

    fun choose(v: Voice) {
        app.settings.voice = v.id; _state.update { it.copy(voiceId = v.id) }
        chain?.let { c -> thread { c.timbre = app.engine.timbre(v) } }
    }
    fun next() { val l = app.voices.voices.value; choose(l[(l.indexOfFirst { it.id == state.value.voiceId } + 1) % l.size]) }
    fun retune() { chain?.let { app.engine.apply(it); it.steps = app.settings.steps } }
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
    internal fun begin() = begin { Mic() }

    private fun begin(feed: () -> Feed) = synchronized(this) {
        val id = ++run; val earlier = worker
        worker = thread(name = "undertone-live") {
            earlier?.join()
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val error = runCatching { loop(id, feed) }.exceptionOrNull()
            chain = null; record(false); synchronized(injected) { injected.clear() }
            // Unless the next session is already waiting to take over.
            if (worker === Thread.currentThread()) _state.update { it.copy(phase = Phase.Off, level = 0f, note = error?.let { e -> e.message ?: "The live voice stopped unexpectedly." } ?: it.note) }
            if (error != null) app.stopService(Intent(app, LiveService::class.java))
        }
    }

    /** Whether other apps get the chosen voice or your own. Takes effect at once, also in the middle of a call. */
    fun inApps(on: Boolean) { app.settings.inApps = on; _state.update { it.copy(inApps = on) }; if (!on && relay != null) { run++; relay = null } }

    /**
     * Takes what [guest] just read from its microphone and returns the voice to put in its place, or null to leave it
     * alone. Called many times a second on that app's own audio thread.
     */
    fun swap(owner: Any, guest: Guest, rate: Int, pcm: ByteArray): ByteArray? {
        if (state.value.guest != guest) _state.update { it.copy(guest = guest) }
        guestSeen = System.nanoTime()
        if (!state.value.inApps) return null
        val r = synchronized(this) {
            val now = relay
            when {
                now != null && now.owner === owner && now.rate == rate && worker?.isAlive == true -> now
                now != null && !now.quiet && worker?.isAlive == true -> return ByteArray(pcm.size) // a second microphone, while the first is still in use
                else -> Relay(owner, rate, { app.settings.cushion }).also { n ->
                    relay = n; app.stopService(Intent(app, LiveService::class.java))
                    _state.update { it.copy(phase = Phase.Starting, note = null) }; begin { n }
                }
            }
        }
        return r.swap(pcm)
    }
    /** Forgets a guest that has gone. Called now and then while one is shown. */
    fun checkGuest() { if (System.nanoTime() - guestSeen > 2_000_000_000L) _state.update { it.copy(guest = null) } }

    /** This phone's own microphone. */
    @SuppressLint("MissingPermission")
    private inner class Mic : Feed {
        private val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        private val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
        init { check(mic.state == AudioRecord.STATE_INITIALIZED) { "The microphone is busy. Close other apps that are using it, then try again." } }
        private val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } else null
        private val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } else null
        private val queue = ArrayBlockingQueue<FloatArray>(6)
        @Volatile private var dropped = false; @Volatile private var closed = false
        private val reader = run {
            mic.startRecording()
            thread(name = "undertone-mic") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                val s = ShortArray(CHUNK)
                while (!closed) {
                    var n = 0; while (n < CHUNK && !closed) { val r = mic.read(s, n, CHUNK - n); if (r <= 0) break; n += r }
                    if (n < CHUNK) break
                    if (!queue.offer(FloatArray(CHUNK) { s[it] / 32768f })) { queue.poll(); dropped = true }
                }
            }
        }
        override fun next(open: () -> Boolean): FloatArray? {
            while (open()) queue.poll(500, TimeUnit.MILLISECONDS)?.let { return it } ?: check(reader.isAlive) { "The microphone was taken by another app." }
            return null
        }
        override fun put(y: FloatArray) {}
        override val waiting get() = queue.size
        override fun behind() = dropped.also { dropped = false }
        override fun close() { closed = true; runCatching { mic.stop() }; reader.join(1000); mic.release(); echo?.release(); noise?.release() }
    }

    private fun loop(id: Int, open: () -> Feed) {
        val push = standIn ?: app.engine.chain(app.voices[state.value.voiceId]).let { chain = it; it::push }
        repeat(3) { push(FloatArray(CHUNK)) } // the first runs are slow; get them out of the way before listening
        var speaker: AudioTrack? = null
        open().use { feed ->
            try {
                scope.clear(); _state.update { if (run == id) it.copy(phase = Phase.On, since = SystemClock.elapsedRealtime()) else it }
                var fed = 0L; var made = 0L; var load = 0f; var late = 0
                while (run == id) {
                    val x = feed.next { run == id } ?: break
                    val s = state.value
                    val t0 = System.nanoTime()
                    val y = push(if (s.muted) FloatArray(CHUNK) else x)
                    val took = (System.nanoTime() - t0) / 1e6f
                    synchronized(injected) { if (injected.size > 0 && y.isNotEmpty()) { val m = injected.take(minOf(injected.size, y.size)); for (i in m.indices) y[i] = (y[i] + m[i]).coerceIn(-1f, 1f) } }
                    fed += x.size; made += y.size; load += (took / 160f - load) * .1f
                    feed.put(y)
                    scope.push(if (s.muted) FloatArray(CHUNK) else x, y)
                    callSink?.invoke(y)
                    synchronized(recorderLock) { recorder?.write(y) }
                    if (s.monitor) (speaker ?: track().also { speaker = it }).write(y, 0, y.size, AudioTrack.WRITE_NON_BLOCKING)
                    else speaker?.let { it.release(); speaker = null }
                    late = if (feed.behind()) 40 else late - 1
                    _state.update { it.copy(level = rms(y).coerceAtMost(.35f) / .35f, load = load, delayMs = ((fed - made) / 16 + took + feed.waiting * 160).toInt(),
                        note = if (late > 0) "This phone is falling behind. Open Tune and choose a faster setting." else null) }
                }
            } finally { speaker?.release() }
        }
    }

    private fun track() = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(CHUNK * 4 * 3).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build().apply { write(FloatArray(CHUNK / 2), 0, CHUNK / 2, AudioTrack.WRITE_NON_BLOCKING); play() }
}
