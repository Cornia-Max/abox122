package app.undertone.clone

import android.net.Uri
import app.undertone.App
import app.undertone.data.Kind
import app.undertone.data.Preview
import app.undertone.data.Voice
import app.undertone.media.PcmFile
import app.undertone.media.decode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

/** Drives "learn a voice" from a file or a recording. Lives outside the screen so rotating the phone doesn't lose it. */
class CloneJob(private val app: App, private val encoder: EncoderFile) {
    sealed interface Step { data object Idle : Step; data class Recording(val seconds: Int, val level: Float) : Step; data class Working(val what: String, val progress: Float) : Step; data class Done(val learned: Learned, val name: String, val preview: Preview) : Step; data class Failed(val why: String) : Step }
    internal val _step = MutableStateFlow<Step>(Step.Idle); val step: StateFlow<Step> = _step
    private val pcm = File(app.cacheDir, "clone.pcm"); private var job: Job? = null
    val needsDownload get() = !encoder.ready

    fun reset() { job?.cancel(); app.studio.stopCapture(); _step.value = Step.Idle }
    fun fromFile(uri: Uri, name: String) = launch(name) { val c = currentCoroutineContext(); decode(app, uri, pcm, MAX_SECONDS) { c.ensureActive(); _step.value = Step.Working("Reading your clip", it) } }
    fun record() {
        _step.value = Step.Recording(0, 0f)
        app.studio.capture(pcm, { s, l -> _step.update { if (it is Step.Recording) Step.Recording(s, l) else it } }) { e ->
            if (_step.value !is Step.Recording) pcm.delete() // the page was closed: throw the recording away
            else if (e != null) _step.value = Step.Failed(e) else launch("") { PcmFile(pcm) }
        }
    }
    fun stopRecording() = app.studio.stopCapture()

    private fun launch(name: String, source: suspend () -> PcmFile) {
        val earlier = job; _step.value = Step.Working("Reading your clip", 0f)
        job = app.scope.launch {
            earlier?.cancelAndJoin()
            try {
                val r = withContext(Dispatchers.Default) { runCatching {
                    val p = source(); ensureActive()
                    val c = coroutineContext
                    encoder.download({ _step.value = Step.Working("One-time download, 387 MB", it) }) { !c.isActive }
                    ensureActive()
                    val l = VoiceCloner.learn(p, encoder.file, app.settings.threads.coerceAtLeast(2)) { w, f -> c.ensureActive(); _step.value = Step.Working(w, f) }
                    l to app.previews.draft(Voice("draft", name, "", Kind.Cloned, l.embedding))
                } }
                _step.value = r.fold({ (l, p) -> Step.Done(l, name, p) }, { Step.Failed(it.message ?: "Something went wrong. Try another clip.") })
            } finally { pcm.delete() }
        }
    }
    fun save(d: Step.Done, name: String): Voice = app.voices.add(name, "Cloned from ${span(d.learned.usedSeconds)} of speech", Kind.Cloned, d.learned.embedding).also { app.previews.keep(it.id, d.preview); reset() }
    companion object { const val MAX_SECONDS = 3600; fun span(s: Int) = if (s < 60) "$s seconds" else if (s < 120) "1 minute" else "${s / 60} minutes" }
}
