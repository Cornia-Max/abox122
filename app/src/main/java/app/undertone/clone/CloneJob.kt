package app.undertone.clone

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import app.undertone.App
import app.undertone.data.Kind
import app.undertone.data.Preview
import app.undertone.data.Voice
import app.undertone.media.PcmFile
import app.undertone.media.decode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** What learning a voice goes through, in order. */
enum class Stage { Reading, Choosing, Fetching, Learning, Sampling }

/**
 * Drives "learn a voice" from a file or a recording. It lives outside the screen and keeps the clip and everything
 * worked out so far on disk, so leaving the screen, a lost connection or a closed app never means starting over.
 */
class CloneJob(private val app: App, private val encoder: EncoderFile, private val online: () -> Boolean = { app.online() }) {
    sealed interface Step {
        data object Idle : Step
        data class Recording(val seconds: Int, val level: Float) : Step
        /** [download] is there while the encoder is coming in. */
        data class Working(val stage: Stage, val progress: Float, val download: EncoderFile.Now? = null) : Step
        /** Everything so far is on the phone. [made] when only a name is missing. */
        data class Paused(val name: String, val seconds: Int, val made: Boolean) : Step
        data class Done(val learned: Learned, val name: String, val preview: Preview) : Step
        /** [again] when there's nothing wrong with the clip. [blocked] when this network won't hand over the encoder. */
        data class Failed(val why: String, val again: Boolean, val blocked: Boolean = false) : Step
    }
    internal val _step = MutableStateFlow<Step>(Step.Idle); val step: StateFlow<Step> = _step
    private val dir = File(app.filesDir, "clone"); private val pcm = File(dir, "clip.pcm"); private val prints = File(dir, "prints.bin"); private val note = File(dir, "draft.json")
    private var job: Job? = null
    /** The voice being learned. It has its id, and so its face, from the start. */
    var id = ""; private set
    private var fetching = false
    /** How far it had come before it was carried on. Going over the clip again must not look like starting over. */
    private var reached = 0f

    /** The clip being learned. [read] once all of it is in [pcm]. */
    private data class Draft(val name: String, val uri: String?, val read: Boolean, val learned: Learned? = null, val id: String = UUID.randomUUID().toString())
    private fun load() = runCatching { JSONObject(note.readText()).let { j -> Draft(j.getString("name"), j.optString("uri").ifEmpty { null }, j.getBoolean("read"), j.optJSONObject("learned")?.let { l ->
        Learned(l.getJSONArray("emb").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }, l.getInt("used"), l.getInt("total"), l.getDouble("snr").toFloat(), l.getDouble("same").toFloat(), l.getBoolean("others")) }, j.getString("id")) } }.getOrNull()?.also { id = it.id }
    private fun store(d: Draft) {
        dir.mkdirs(); id = d.id; val j = JSONObject().put("id", d.id).put("name", d.name).put("uri", d.uri.orEmpty()).put("read", d.read)
        d.learned?.let { l -> j.put("learned", JSONObject().put("emb", JSONArray(l.embedding.map { it.toDouble() })).put("used", l.usedSeconds).put("total", l.totalSeconds).put("snr", l.snr.toDouble()).put("same", l.consistency.toDouble()).put("others", l.droppedOthers)) }
        File(note.path + ".tmp").apply { writeText(j.toString()); renameTo(note) }
    }
    private fun paused() = load()?.let { d -> Step.Paused(d.name, if (d.read) PcmFile(pcm).seconds else 0, d.learned != null) } ?: Step.Idle

    init { _step.value = paused() }

    val needsDownload get() = !encoder.ready
    /** How far along the whole thing is. The download, when there is one, takes the most time. */
    fun overall(s: Step): Float = when (s) {
        is Step.Working -> (if (fetching) floatArrayOf(0f, .05f, .08f, .78f, .95f, 1f) else floatArrayOf(0f, .15f, .25f, .25f, .85f, 1f)).let { it[s.stage.ordinal] + (it[s.stage.ordinal + 1] - it[s.stage.ordinal]) * s.progress.coerceIn(0f, 1f) }.coerceAtLeast(reached)
        is Step.Done -> 1f
        is Step.Paused, is Step.Failed -> load()?.let { d -> if (d.learned != null) .95f else if (!d.read) 0f else if (encoder.ready) .78f else .08f + .7f * encoder.have / encoder.bytes } ?: 0f
        else -> 0f
    }
    /** Megabytes of the encoder: here already, and in all. */
    val fetched get() = (encoder.have / 1_000_000).toInt() to (encoder.bytes / 1_000_000).toInt()

    fun fromFile(uri: Uri, name: String) {
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } // to read it again after a restart
        fresh(Draft(name, uri.toString(), false)); carryOn()
    }
    fun record() {
        fresh(Draft("", null, true)); _step.value = Step.Recording(0, 0f)
        app.studio.capture(pcm, { s, l -> _step.update { if (it is Step.Recording) Step.Recording(s, l) else it } }) { e -> if (e != null) _step.value = Step.Failed(e, false) else if (_step.value is Step.Recording) carryOn() }
    }
    fun stopRecording() = app.studio.stopCapture()
    private fun fresh(d: Draft) { val earlier = job; earlier?.cancel(); encoder.interrupt(); prints.delete(); pcm.delete(); store(d) }

    /** Stops for now. Nothing is thrown away. */
    fun pause() { job?.cancel(); encoder.interrupt(); _step.value = paused() }
    /** Throws the clip and everything learned from it away. The encoder stays. */
    fun discard() {
        val w = job; w?.cancel(); encoder.interrupt(); app.studio.stopCapture(); note.delete(); _step.value = Step.Idle
        app.scope.launch { w?.join(); if (_step.value == Step.Idle) dir.deleteRecursively() }
    }

    /** Goes on from wherever it stopped. [given] is a copy of the encoder the person fetched with a browser. */
    fun carryOn(given: Uri? = null) {
        val start = load() ?: return; val earlier = job; fetching = needsDownload; reached = overall(paused()); _step.value = Step.Working(if (given != null) Stage.Fetching else Stage.Reading, 0f); app.keepGoing()
        job = app.scope.launch {
            earlier?.cancelAndJoin()
            val r = withContext(Dispatchers.Default) { runCatching {
                val context = coroutineContext; fun tell(s: Stage, p: Float, d: EncoderFile.Now? = null) { if (context.isActive) _step.value = Step.Working(s, p, d) }; val stopped = { !context.isActive }
                var d = start
                if (given != null) app.contentResolver.openInputStream(given)!!.use { i -> encoder.adopt(i, stopped) { tell(Stage.Fetching, it.have / it.bytes.toFloat(), it) } }
                if (d.learned == null) {
                    if (!d.read) {
                        try { decode(app, Uri.parse(d.uri), pcm, MAX_SECONDS) { context.ensureActive(); tell(Stage.Reading, it) } }
                        catch (e: SecurityException) { throw CloneException("That file can't be opened any more. Choose it again.") } catch (e: IOException) { throw CloneException(e.message ?: "That file couldn't be read.") }
                        d = d.copy(read = true); store(d)
                    }
                    val p = PcmFile(pcm); val report = { s: Stage, f: Float -> context.ensureActive(); tell(s, f) }
                    val best = VoiceCloner.choose(p, report) // before the big download, in case the clip is no good
                    encoder.download(online, stopped) { tell(Stage.Fetching, it.have / it.bytes.toFloat(), it) }
                    ensureActive()
                    d = d.copy(learned = VoiceCloner.learn(p, best, encoder.file, app.settings.threads.coerceAtLeast(2), Prints(prints), report)); store(d)
                }
                tell(Stage.Sampling, .5f)
                val l = d.learned!!; Step.Done(l, d.name, app.previews.draft(Voice("draft", d.name, "", Kind.Cloned, l.embedding)))
            } }
            ensureActive()
            _step.value = r.getOrElse { e -> Step.Failed(e.message ?: "Something went wrong. Try again.", e !is CloneException, (e as? DownloadException)?.blocked == true) }
        }
    }
    fun save(d: Step.Done, name: String): Voice = app.voices.add(name, "Cloned from ${span(d.learned.usedSeconds)} of speech", Kind.Cloned, d.learned.embedding, id = id).also { app.previews.keep(it.id, d.preview); discard() }
    companion object { const val MAX_SECONDS = 3600; fun span(s: Int) = if (s < 60) "$s seconds" else if (s < 120) "1 minute" else "${s / 60} minutes" }
}

/** Whether Android has a network to offer. It says no to an app in the background, so ask while [App.keepGoing] holds. */
fun App.online(): Boolean = getSystemService(ConnectivityManager::class.java).let { m -> m.activeNetwork?.let(m::getNetworkCapabilities)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
