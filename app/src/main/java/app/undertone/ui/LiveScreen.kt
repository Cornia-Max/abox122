package app.undertone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.R
import app.undertone.live.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun LiveScreen(app: App, s: Live.State, nav: Nav) {
    val voices by app.voices.voices.collectAsStateWithLifecycle()
    val voice = voices.firstOrNull { it.id == s.voiceId } ?: app.voices[null]
    val withMic = rememberMic(app); val c = MaterialTheme.colorScheme; val on = s.phase == Live.Phase.On
    Column(Modifier.fillMaxSize()) {
        // The paper runs up under the status bar.
        Box(Modifier.weight(1f).fillMaxWidth().background(c.surfaceContainerLowest).windowInsetsPadding(WindowInsets.statusBars)) {
            if (on) {
                LiveChart(app.live.scope, Modifier.fillMaxSize())
                Column(Modifier.fillMaxSize()) { for (t in listOf("You", voice.name)) Box(Modifier.weight(1f)) { Text(t, Modifier.background(c.surfaceContainerLowest).padding(start = Gutter, end = 10.dp, bottom = 3.dp), style = MaterialTheme.typography.titleLarge) } }
            } else Print(app.previews[voice.id]?.picture, Modifier.fillMaxSize(), c.onSurface)
        }
        Row(Modifier.padding(start = Gutter, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(voice.name, style = MaterialTheme.typography.displayLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(when { s.phase == Live.Phase.Starting -> "Warming up"; on && s.muted -> "Muted"; on -> "On air, %.1f s behind you".format(s.delayMs / 1000f); else -> voice.about }, style = MaterialTheme.typography.bodyLarge, color = if (on && !s.muted) c.onErrorContainer else c.onSurfaceVariant)
            }
            Playing(app, voice.id, voice.name) { app.studio.preview(voice) }
            IconButton({ nav.tuning = true }, Modifier.size(56.dp)) { Icn(R.drawable.ic_tune, "Tune the voice") }
        }
        val list = rememberLazyListState(voices.indexOf(voice).coerceAtLeast(0))
        LazyRow(Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroupSemantics(), list, contentPadding = PaddingValues(horizontal = Gutter - 10.dp)) {
            items(voices, { it.id }) { v ->
                val here = v.id == voice.id
                Box(Modifier.height(48.dp).selectable(here, role = Role.RadioButton) { app.live.choose(v) }.padding(horizontal = 10.dp).drawBehind { if (here) drawRect(c.onSurface, Offset(0f, size.height - 4.dp.toPx()), Size(size.width, 4.dp.toPx())) }, Alignment.Center) {
                    Text(v.name, style = MaterialTheme.typography.headlineSmall, color = if (here) c.onSurface else c.onSurfaceVariant)
                }
            }
        }
        Rule()
        s.note?.let { Problem(it, Modifier.padding(top = 12.dp)) }
        val off = s.phase == Live.Phase.Off
        Keys(Modifier.padding(top = 16.dp, bottom = 18.dp)) {
            Key(if (off) "Go live" else if (on) "Stop" else "Starting", { if (off) withMic(app.live::start) else app.live.stop() }, Modifier.weight(1.7f), if (off) R.drawable.ic_mic else R.drawable.ic_stop, tone = if (off) Tone.Ink else Tone.Signal, tall = true)
            Key("Mute", { app.live.mute(!s.muted) }, Modifier.weight(1f), if (s.muted) R.drawable.ic_mic_off else R.drawable.ic_mic, on, on = s.muted, tall = true)
            Key("Hear me", { app.live.monitor(!s.monitor) }, Modifier.weight(1f), R.drawable.ic_headphones, on = s.monitor, tall = true)
            Key("Record", { app.live.record(!s.recording) }, Modifier.weight(1f), R.drawable.ic_live, on, on = s.recording, tall = true)
        }
    }
}
private fun Modifier.selectableGroupSemantics() = semantics { selectableGroup() }

@Composable fun TuneScreen(app: App, onAbout: () -> Unit, onBack: () -> Unit) {
    val set = app.settings; val scope = rememberCoroutineScope(); val c = MaterialTheme.colorScheme
    var melody by remember { mutableFloatStateOf(set.melody) }; var expression by remember { mutableFloatStateOf(set.expression) }; var pitch by remember { mutableFloatStateOf(set.pitch) }; var gate by remember { mutableStateOf(set.gate) }
    var testing by remember { mutableStateOf<Float?>(null) }; var speed by remember { mutableFloatStateOf(set.speed) }
    val live by app.live.state.collectAsStateWithLifecycle(); val off = live.phase == Live.Phase.Off
    fun percent(v: Float) = "${(v * 100 + .5f).toInt()}%"
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Head("Tune", onBack); Spacer(Modifier.height(12.dp))
        Fader("Your melody", "Follows the rise and fall of your speech. Very high settings can sound a little rough.", melody, 0f..1f, ::percent, { melody = it; set.melody = it; app.live.retune() }); Spacer(Modifier.height(26.dp))
        Fader("Your energy", "Keeps whispers quiet and shouts loud.", expression, 0f..1f, ::percent, { expression = it; set.expression = it; app.live.retune() }); Spacer(Modifier.height(26.dp))
        Fader("Pitch", "In semitones. 0 is the voice's own pitch and sounds most natural.", pitch, -4f..4f, { if (it == 0f) "0" else "%+.0f".format(it) }, { pitch = it; set.pitch = it; app.live.retune() }, 7)
        Rule(Modifier.padding(top = 26.dp))
        Row(Modifier.fillMaxWidth().toggleable(gate, role = Role.Switch) { gate = it; set.gate = it; app.live.retune() }.padding(horizontal = Gutter, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) { Text("Silence between words", style = MaterialTheme.typography.titleLarge); Text("Cuts room noise whenever you stop talking.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
            Switch(gate, null)
        }
        Rule(); Sub("Speed on this phone", Modifier.padding(top = 0.dp))
        Words(when { testing != null -> "Testing"; speed == 0f -> "Run the test once, so Undertone can pick the fastest settings for your phone."; speed < .65f -> "Fast enough. One second of speech takes %.2f s to convert.".format(speed); speed < .95f -> "Only just fast enough, so Undertone uses its lighter setting."; else -> "Too slow for live use. Convert still works." })
        if (testing != null) Meter(testing ?: 0f, Modifier.padding(horizontal = Gutter, vertical = 38.dp))
        else Keys(Modifier.padding(vertical = 16.dp)) { Key(if (off) "Test speed" else "Stop the live voice to test", { testing = 0f; scope.launch { runCatching { withContext(Dispatchers.Default) { app.engine.tune { testing = it } } }.onSuccess { speed = it }; testing = null } }, Modifier.weight(1f), R.drawable.ic_gauge, off) }
        Rule(); Link("Privacy, limits and credits", null, onClick = onAbout); Rule(); Spacer(Modifier.height(28.dp))
    }
}

/** A line that goes somewhere. */
@Composable fun Link(title: String, about: String?, onClick: () -> Unit) = Surface(onClick, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
    Row(Modifier.heightIn(min = 64.dp).padding(start = Gutter, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title, style = if (about == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall); if (about != null) Text(about, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Icn(R.drawable.ic_chevron_right)
    }
}

@Composable fun AboutScreen(onBack: () -> Unit) = Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
    Head("About", onBack)
    for ((title, text) in listOf(
        "Your voice stays here" to "Everything is converted on this phone. There's no account, no advertising and no tracking. Undertone goes online for one download when you first clone a voice, and for the calls you open.",
        "Where it works" to "Calls opened from the Calls tab get your new voice. Android doesn't let one app replace another app's microphone, so the separate Discord app and ordinary phone calls hear your real voice.",
        "Whose voice" to "Clone your own voice, or that of an adult who agreed. Don't use a voice to pass as someone else, or to get money or personal details out of people.",
        "Credits" to "Voice model: MeanVC2 by ASLP-lab, converted by kiarina, Apache 2.0. Voice learning: a speaker encoder built on WavLM and UniSpeech, CC BY-SA 3.0. The built-in voices and the line they speak come from LibriSpeech, CC BY 4.0. Icons: Lucide, ISC. Lettering: Barlow by Jeremy Tribby, SIL Open Font License.",
    )) { Sub(title); Words(text) }
    Spacer(Modifier.height(32.dp))
}
