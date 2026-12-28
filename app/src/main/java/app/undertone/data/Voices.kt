package app.undertone.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import app.undertone.media.frame
import app.undertone.engine.EMBEDDING
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

enum class Kind { BuiltIn, Cloned, Blended }

data class Voice(val id: String, val name: String, val about: String, val kind: Kind, val embedding: FloatArray,
                 /** For a blend: the two voices it came from, and how much of it is the second. */
                 val parents: List<String> = emptyList(), val share: Float = .5f) {
    override fun equals(other: Any?) = other is Voice && other.id == id && other.name == name
    override fun hashCode() = id.hashCode()
}

fun norm(v: FloatArray): Float { var s = 0f; for (x in v) s += x * x; return sqrt(s) }
fun cosine(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s / (norm(a) * norm(b) + 1e-9f) }

/** Mixes two voiceprints and keeps their usual magnitude, so the result is a voice in its own right. */
fun blend(a: Voice, b: Voice, t: Float): FloatArray {
    val m = FloatArray(EMBEDDING) { a.embedding[it] * (1 - t) + b.embedding[it] * t }
    val k = (norm(a.embedding) * (1 - t) + norm(b.embedding) * t) / norm(m)
    return FloatArray(EMBEDDING) { m[it] * k }
}

/** Built-in voices plus the user's own. Voiceprints never leave the phone. */
class VoiceStore(context: Context) {
    private val file = File(context.filesDir, "voices.json")
    private val builtIn = JSONObject(context.assets.open("presets.json").bufferedReader().readText()).let { j ->
        j.keys().asSequence().map { n -> j.getJSONObject(n).let { Voice("preset:$n", n, it.getString("desc"), Kind.BuiltIn, floats(it.getJSONArray("emb"))) } }.toList()
    }
    private val own = MutableStateFlow(read())
    private val all = MutableStateFlow(own.value + builtIn)
    val voices: StateFlow<List<Voice>> = all

    operator fun get(id: String?) = all.value.firstOrNull { it.id == id } ?: builtIn.first { it.name == "Juno" }
    fun add(name: String, about: String, kind: Kind, embedding: FloatArray, parents: List<String> = emptyList(), share: Float = .5f, id: String = UUID.randomUUID().toString()) = Voice(id, name.trim().ifEmpty { "My voice" }, about, kind, embedding, parents, share).also { write(listOf(it) + own.value) }
    fun rename(id: String, name: String) = write(own.value.map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }) else it })
    fun delete(id: String) = write(own.value.filter { it.id != id })

    private fun write(list: List<Voice>) {
        val j = JSONArray()
        for (v in list) j.put(JSONObject().put("id", v.id).put("name", v.name).put("about", v.about).put("kind", v.kind.name).put("parents", JSONArray(v.parents)).put("share", v.share.toDouble()).put("emb", JSONArray(v.embedding.map { it.toDouble() })))
        File(file.path + ".tmp").apply { writeText(j.toString()); renameTo(file) }
        own.value = list; all.value = list + builtIn
    }
    private fun read(): List<Voice> = runCatching {
        val j = JSONArray(file.readText())
        List(j.length()) { i -> j.getJSONObject(i).let { Voice(it.getString("id"), it.getString("name"), it.getString("about"), Kind.valueOf(it.getString("kind")), floats(it.getJSONArray("emb")), it.optJSONArray("parents")?.let { p -> List(p.length(), p::getString) }.orEmpty(), it.optDouble("share", .5).toFloat()) } }
    }.getOrDefault(emptyList())
    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
}

/** Converted clips, newest first. The file name carries the time, voice and title. */
class ClipStore(context: Context) {
    data class Clip(val file: File, val title: String, val voice: String, val seconds: Int, val frame: Bitmap?) {
        val isVideo get() = file.extension != "m4a"
        val made get() = file.name.substringBefore('_').toLongOrNull() ?: file.lastModified()
        val bytes by lazy { file.length() }
        val type get() = when (file.extension) { "m4a" -> "audio/mp4"; "webm" -> "video/webm"; else -> "video/mp4" }
        val shareName get() = "$title ($voice).${file.extension}"
    }
    private val dir = File(context.filesDir, "clips").apply { mkdirs() }
    private val state = MutableStateFlow<List<Clip>>(emptyList())
    val clips: StateFlow<List<Clip>> = state
    private val known = HashMap<String, Clip>()

    fun newFile(title: String, voice: String, extension: String): File {
        fun safe(t: String) = t.replace(Regex("[^\\p{L}\\p{N} -]"), " ").replace(Regex(" +"), " ").trim().take(40)
        return File(dir, "${System.currentTimeMillis()}_${safe(voice)}_${safe(title).ifEmpty { "Clip" }}.$extension")
    }
    /** Reads the folder again. Slow for videos, so call it off the main thread. */
    @Synchronized fun refresh() {
        state.value = dir.listFiles { f -> f.extension in listOf("m4a", "mp4", "webm") }.orEmpty().sortedByDescending { it.name }.mapNotNull { f ->
            known[f.name] ?: runCatching {
                var ms = 0L
                val frame = frame { r -> r.setDataSource(f.path); ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0; if (f.extension == "m4a") error("no picture") }
                val (_, voice, title) = f.nameWithoutExtension.split("_", limit = 3)
                Clip(f, title, voice, ((ms + 500) / 1000).toInt(), frame).also { known[f.name] = it }
            }.getOrNull()
        }
    }
    fun delete(c: Clip) { c.file.delete(); state.value = state.value.filter { it != c } }
}

class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var voice: String? get() = p.getString("voice", null); set(v) = p.edit().putString("voice", v).apply()
    var melody: Float get() = p.getFloat("melody", .6f); set(v) = p.edit().putFloat("melody", v).apply()
    var expression: Float get() = p.getFloat("expression", .6f); set(v) = p.edit().putFloat("expression", v).apply()
    var pitch: Float get() = p.getFloat("pitch", 0f); set(v) = p.edit().putFloat("pitch", v).apply()
    /** Voice-ready apps get the chosen voice; otherwise they get your own. */
    var inApps: Boolean get() = p.getBoolean("inApps", true); set(v) = p.edit().putBoolean("inApps", v).apply()
    var gate: Boolean get() = p.getBoolean("gate", true); set(v) = p.edit().putBoolean("gate", v).apply()
    /** How this phone is set up for speed. [steps] is the live quality from 1 to 3, [cushion] the extra delay in other apps, in ms. */
    var threads: Int get() = p.getInt("threads", 2); set(v) = p.edit().putInt("threads", v).apply()
    var steps: Int get() = p.getInt("steps", 2); set(v) = p.edit().putInt("steps", v).apply()
    /** Whether the question about notifications has been put. */
    var asked: Boolean get() = p.getBoolean("asked", false); set(v) = p.edit().putBoolean("asked", v).apply()
    var cushion: Int get() = p.getInt("cushion", 0); set(v) = p.edit().putInt("cushion", v).apply()
    /** From the speed test: the share of its time this phone needs for quality 1, 2 and 3, and what suits it best. Empty before the test. */
    var loads: List<Float> get() = p.getString("loads", null)?.split(" ")?.mapNotNull(String::toFloatOrNull)?.takeIf { it.size == 3 }.orEmpty(); set(v) = p.edit().putString("loads", v.joinToString(" ")).apply()
    var bestThreads: Int get() = p.getInt("bestThreads", 2); set(v) = p.edit().putInt("bestThreads", v).apply()
    val bestSteps get() = loads.let { if (it.isEmpty() || it[1] < SMOOTH) 2 else 1 }

    /** Everything on the Tune page, so a reset can be undone. */
    data class Tuning(val melody: Float = .6f, val expression: Float = .6f, val pitch: Float = 0f, val gate: Boolean = true, val threads: Int, val steps: Int, val cushion: Int = 0)
    val fresh get() = Tuning(threads = bestThreads, steps = bestSteps)
    var tuning: Tuning get() = Tuning(melody, expression, pitch, gate, threads, steps, cushion)
        set(t) { melody = t.melody; expression = t.expression; pitch = t.pitch; gate = t.gate; threads = t.threads; steps = t.steps; cushion = t.cushion }
    /** Above this share a phone has too little to spare for the moments it is busy. */
    companion object { const val SMOOTH = .65f }
}
