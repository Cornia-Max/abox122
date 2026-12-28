package app.undertone.live

import android.content.Context
import app.undertone.App
import app.undertone.media.readWav
import app.undertone.data.Settings
import app.undertone.data.Voice
import app.undertone.engine.*
import kotlin.system.measureNanoTime

/** Owns the voice models. They are loaded once and kept: closing them while a stream is running would crash natively. */
class Engine(private val context: Context, private val settings: Settings) {
    private val app get() = context.applicationContext as App
    private var models: VoiceModels? = null
    private var loadedThreads = 0
    /** What there is to choose from. The models gain nothing from more than four. */
    val cores = 1..Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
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

    /** Finds the number of processor cores that is quickest on this phone, and what each quality costs with it. */
    suspend fun tune(progress: (Float) -> Unit) {
        val x = sample(); val voice = app.voices[null]; val options = cores; val all = options.last + 2; var done = 0
        fun load(m: VoiceModels, steps: Int): Float {
            val c = VoiceChain(m, m.timbre(voice.embedding), steps); val times = ArrayList<Long>()
            for (k in 0 until 24) { val from = (k * CHUNK) % (x.size - CHUNK); times += measureNanoTime { c.push(x.copyOfRange(from, from + CHUNK)) } }
            progress(++done / all.toFloat()); return times.drop(6).sorted().let { it[(it.size * .8f).toInt()] } / 160e6f
        }
        val results = options.map { t -> t to open(t).use { load(it, 2) } }; val (threads, two) = results.minBy { it.second }
        settings.loads = open(threads).use { m -> listOf(load(m, 1), two, load(m, 3)) }; settings.bestThreads = threads
        settings.steps = settings.bestSteps; cores(threads)
    }
    /** Uses [n] processor cores from now on. Waits for a preview that is being made, and does nothing to a voice that is live. */
    suspend fun cores(n: Int) { settings.threads = n; app.previews.idle { synchronized(this) { if (!inUse() && loadedThreads != n) { models?.close(); models = null } } } }
    private fun inUse() = app.let { it.live.state.value.phase != Live.Phase.Off || it.studio.state.value.run { busy || loading != null } }
}
