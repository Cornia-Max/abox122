package app.undertone

import android.app.Application
import app.undertone.clone.CloneJob
import app.undertone.clone.EncoderFile
import app.undertone.data.ClipStore
import app.undertone.data.Previews
import app.undertone.data.Settings
import app.undertone.data.VoiceStore
import app.undertone.live.Engine
import app.undertone.live.Live
import app.undertone.live.Studio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var voices: VoiceStore; lateinit var clips: ClipStore; lateinit var settings: Settings; lateinit var engine: Engine
    lateinit var live: Live; lateinit var studio: Studio; lateinit var clone: CloneJob; lateinit var previews: Previews
    override fun onCreate() {
        super.onCreate()
        voices = VoiceStore(this); clips = ClipStore(this); settings = Settings(this)
        engine = Engine(this, settings); live = Live(this); studio = Studio(this); clone = CloneJob(this, EncoderFile(filesDir)); previews = Previews(this)
        scope.launch(Dispatchers.IO) { clips.refresh() }
    }
}
