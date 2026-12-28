package app.undertone.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.R
import app.undertone.live.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The whole screen is the voice: swipe it for another one, wake it up to go live. */
@Composable fun LiveScreen(app: App, s: Live.State, nav: Nav) {
    val voices by app.voices.voices.collectAsStateWithLifecycle()
    val voice = voices.firstOrNull { it.id == s.voiceId } ?: app.voices[null]
    val withMic = rememberMic(app); val on = s.phase == Live.Phase.On; val off = s.phase == Live.Phase.Off; val guest = s.guest?.takeIf { s.inApps && !off }
    val pages = rememberPagerState(voices.indexOf(voice).coerceAtLeast(0)) { voices.size }
    LaunchedEffect(voice.id, voices.size) { val at = voices.indexOfFirst { it.id == voice.id }; if (at >= 0 && at != pages.settledPage) pages.animateScrollToPage(at) }
    LaunchedEffect(pages, voices) { snapshotFlow { pages.settledPage }.drop(1).collect { voices.getOrNull(it)?.let { v -> if (v.id != app.live.state.value.voiceId) app.live.choose(v) } } }
    val skin by animateColorAsState(lookOf(voice).skin, tween(260), label = "skin")
    VoiceTheme(skin) { Column(Modifier.fillMaxSize().background(skin)) {
        val live by rememberLivePose(app.live.scope, on, s.muted, voice.id)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(pages, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { voices.getOrNull(it)?.id ?: it }) { n ->
                val v = voices.getOrNull(n) ?: return@HorizontalPager; val speaking by rememberSpeaking(app, v.id, Asleep); val talks = app.studio.state.collectAsState().value.playing == v.id
                Face(lookOf(v), Modifier.fillMaxSize().semantics { contentDescription = v.name }, { if (talks) speaking else if (v.id == voice.id) live else Pose() }, -.035f)
            }
            val hair = lookOf(voice).hair; val top = if (hair.luminance() > .4f) Color.Black else Color.White
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 6.dp), Arrangement.End) {
                CompositionLocalProvider(LocalContentColor provides top) { IconButton({ nav.tuning = true }, Modifier.size(52.dp)) { Icn(R.drawable.ic_tune, "Tune the voice", size = 26.dp) } }
            }
        }
        Row(Modifier.background(skin).padding(start = Gutter, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(voice.name, style = MaterialTheme.typography.displayLarge, autoSize = TextAutoSize.StepBased(30.sp, MaterialTheme.typography.displayLarge.fontSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(when { s.phase == Live.Phase.Starting -> "Waking up"; on && s.muted -> "Muted"; guest != null -> "Talking in ${guest.name}"; on -> "Talking %.1f s behind you".format(s.delayMs / 1000f); else -> voice.about }, style = MaterialTheme.typography.titleMedium)
            }
            if (off) Playing(app, voice.id, voice.name) { app.studio.preview(voice) }
        }
        val list = rememberLazyListState(voices.indexOf(voice).coerceAtLeast(0))
        LazyRow(Modifier.fillMaxWidth().padding(top = 14.dp).semantics { selectableGroup() }, list, contentPadding = PaddingValues(horizontal = Gutter - 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(voices, { it.id }) { v ->
                val here = v.id == voice.id
                Box(Modifier.size(56.dp).clip(CircleShape).selectable(here, role = Role.RadioButton) { app.live.choose(v) }.semantics { contentDescription = v.name }.border(if (here) 3.dp else 0.dp, if (here) Color.Black else Color.Transparent, CircleShape).padding(5.dp), Alignment.Center) { Face(lookOf(v), Modifier.fillMaxSize().clip(CircleShape).border(1.5.dp, Color.Black.copy(alpha = .16f), CircleShape)) }
            }
        }
        s.note?.let { Problem(it, Modifier.padding(top = 12.dp)) }
        if (off) Keys(Modifier.padding(top = 16.dp, bottom = 10.dp)) { Key("Go live", { withMic(app.live::start) }, Modifier.weight(1f), R.drawable.ic_mic, tone = Tone.Ink, big = true) }
        else Keys(Modifier.padding(top = 16.dp, bottom = 10.dp)) {
            if (guest != null) Key("Use mine", { app.live.inApps(false) }, Modifier.weight(1.25f), R.drawable.ic_stop, tone = Tone.Ink, tall = true)
            else Key(if (on) "Stop" else "Cancel", app.live::stop, Modifier.weight(1.25f), R.drawable.ic_stop, tone = Tone.Ink, tall = true)
            Key("Mute", { app.live.mute(!s.muted) }, Modifier.weight(1f), if (s.muted) R.drawable.ic_mic_off else R.drawable.ic_mic, on, on = s.muted, tall = true)
            Key("Hear me", { app.live.monitor(!s.monitor) }, Modifier.weight(1f), R.drawable.ic_headphones, on = s.monitor, tall = true)
            Key("Record", { app.live.record(!s.recording) }, Modifier.weight(1f), R.drawable.ic_record, on, on = s.recording, tall = true)
        }
    } }
}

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
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth().toggleable(gate, role = Role.Switch) { gate = it; set.gate = it; app.live.retune() }.padding(horizontal = Gutter, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) { Text("Silence between words", style = MaterialTheme.typography.titleLarge); Text("Cuts room noise whenever you stop talking.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
            Switch(gate, null)
        }
        Sub("Speed on this phone", Modifier)
        Words(when { testing != null -> "Testing"; speed == 0f -> "Run the test once, so Undertone can pick the fastest settings for your phone."; speed < .65f -> "Fast enough. One second of speech takes %.2f s to convert.".format(speed); speed < .95f -> "Only just fast enough, so Undertone uses its lighter setting."; else -> "Too slow for live use. Convert still works." })
        if (testing != null) Meter(testing ?: 0f, Modifier.padding(horizontal = Gutter, vertical = 36.dp))
        else Keys(Modifier.padding(vertical = 16.dp)) { Key(if (off) "Test speed" else "Stop the live voice to test", { testing = 0f; scope.launch { runCatching { withContext(Dispatchers.Default) { app.engine.tune { testing = it } } }.onSuccess { speed = it }; testing = null } }, Modifier.weight(1f), R.drawable.ic_gauge, off) }
        Spacer(Modifier.height(10.dp)); Link("Privacy, limits and credits", null, onClick = onAbout); Spacer(Modifier.height(28.dp))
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
        "Your voice stays here" to "Everything is converted on this phone. There's no account, no advertising and no tracking. Undertone goes online for one download when you first clone a voice, and for the calls you open. Apps you make voice-ready get their sound from Undertone inside the phone, without the internet.",
        "Where it works" to "In any app you make voice-ready on the Apps tab, and in calls you open there. Ordinary phone calls can't be changed, because Android handles those itself.",
        "Whose voice" to "Clone your own voice, or that of an adult who agreed. Don't use a voice to pass as someone else, or to get money or personal details out of people.",
        "Credits" to "Voice model: MeanVC2 by ASLP-lab, converted by kiarina, Apache 2.0. Voice learning: a speaker encoder built on WavLM and UniSpeech, CC BY-SA 3.0. The built-in voices and the line they speak come from LibriSpeech, CC BY 4.0. Icons: Lucide, ISC. Lettering: Gabarito by Naipe Foundry, SIL Open Font License. Rewriting apps: smali by Ben Gruver and Google, BSD, and apksig from the Android Open Source Project, Apache 2.0.",
    )) { Sub(title); Words(text) }
    Spacer(Modifier.height(32.dp))
}
