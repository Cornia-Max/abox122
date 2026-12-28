package app.undertone.data

import androidx.compose.runtime.mutableStateMapOf
import app.undertone.App
import app.undertone.engine.Picture
import app.undertone.engine.Sonagram
import app.undertone.media.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class Preview(val audio: FloatArray, val picture: Picture)

/** Every voice saying the same line, with its picture. Built-in ones ship with the app; the rest are made once and kept. */
class Previews(private val app: App) {
    private val dir = File(app.filesDir, "previews").apply { mkdirs() }
    private val ready = mutableStateMapOf<String, Preview>()
    private val one = Mutex()

    init { app.scope.launch { for (v in app.voices.voices.value) make(v) } }

    operator fun get(id: String): Preview? = ready[id]

    suspend fun make(v: Voice): Preview? = ready[v.id] ?: one.withLock {
        ready[v.id] ?: withContext(Dispatchers.Default) {
            runCatching {
                val f = File(dir, v.id)
                val x = if (v.kind == Kind.BuiltIn) readWav(app.assets.open("previews/${v.name}.wav")) else if (f.exists()) fromPcm16(f.readBytes()) else convert(v).also { f.writeBytes(toPcm16(it)) }
                Preview(x, Sonagram.of(x))
            }.getOrNull()
        }?.also { ready[v.id] = it }
    }
    /** Makes a preview without keeping it, for voices that aren't saved yet. */
    suspend fun draft(v: Voice): Preview = idle { withContext(Dispatchers.Default) { convert(v).let { Preview(it, Sonagram.of(it)) } } }
    /** Runs [then] while no preview is being made. */
    suspend fun <T> idle(then: suspend () -> T): T = one.withLock { then() }
    fun keep(id: String, p: Preview) { ready[id] = p; app.scope.launch(Dispatchers.IO) { File(dir, id).writeBytes(toPcm16(p.audio)) } }
    fun drop(id: String) { ready.remove(id); File(dir, id).delete() }
    private fun convert(v: Voice) = app.engine.convert(v, app.engine.sample(), 2)
}
