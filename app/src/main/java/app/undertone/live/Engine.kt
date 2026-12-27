package app.undertone.live

import android.content.Context
import app.undertone.media.readWav
import app.undertone.data.Settings
import app.undertone.data.Voice
import app.undertone.engine.*
import kotlin.system.measureNanoTime

/** Owns the voice models. They are loaded once and kept: closing them while a stream is running would crash natively. */
class Engine(private val context: Context, private val settings: Settings) {
    private var models: VoiceModels? = null
    private var loadedThreads = 0
    private val timbres = HashMap<String, Timbre>()

    private fun open(threads: Int) = VoiceModels(threads) { n -> context.assets.open("models/$n").use { it.readBytes() } }
    @Synchronized fun models(): VoiceModels = models ?: open(settings.threads).also { models = it; loadedThreads = settings.threads }
    @Synchronized fun timbre(v: Voice): Timbre = timbres.getOrPut(v.id) { models().timbre(v.embedding) }

    fun chain(v: Voice, steps: Int = settings.steps) = VoiceChain(models(), timbre(v), steps).apply { apply(this) }
    fun apply(c: VoiceChain) { c.melody = settings.melody; c.expression = settings.expression; c.pitch = settings.pitch; c.gate = settings.gate }

    fun sample(): FloatArray = readWav(context.assets.open("sample.wav"))

    /** Converts a whole recording, adding silence at the end to flush what is still in the pipeline. */
    fun convert(v: Voice, x: FloatArray, steps: Int = 3): FloatArray {
        val c = chain(v, steps); val out = FloatQueue(x.size + CHUNK * 8); var at = 0
        while (at < x.size + CHUNK * 4) { val b = FloatArray(CHUNK); if (at < x.size) x.copyInto(b, 0, at, minOf(x.size, at + CHUNK)); out.add(c.push(b)); at += CHUNK }
        return out.peek(minOf(out.size, x.size))
    }

    /** Finds the quickest thread count on this phone. Returns the share of real time each second of speech needs. */
    fun tune(progress: (Float) -> Unit): Float {
        val x = sample(); val voice = (context.applicationContext as app.undertone.App).voices[null]
        val options = listOf(1, 2, 3, 4).filter { it <= Runtime.getRuntime().availableProcessors() }
        val results = options.mapIndexed { i, t ->
            val load = open(t).use { m ->
                val c = VoiceChain(m, m.timbre(voice.embedding), 2); val times = ArrayList<Long>()
                for (k in 0 until 24) { val from = (k * CHUNK) % (x.size - CHUNK); times += measureNanoTime { c.push(x.copyOfRange(from, from + CHUNK)) } }
                progress((i + 1f) / options.size)
                times.drop(6).sorted().let { it[(it.size * .8f).toInt()] } / 160e6f
            }
            t to load
        }
        val (threads, load) = results.minBy { it.second }
        settings.threads = threads; settings.steps = if (load > .65f) 1 else 2; settings.speed = load
        synchronized(this) { if (!inUse() && loadedThreads != threads) { models?.close(); models = null } }
        return load
    }
    private fun inUse() = (context.applicationContext as app.undertone.App).let { it.live.state.value.phase != Live.Phase.Off || it.studio.state.value.run { busy || loading != null } }
}
