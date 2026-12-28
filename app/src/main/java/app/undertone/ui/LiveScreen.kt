package app.undertone.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.R
import app.undertone.data.Settings
import app.undertone.engine.Scope
import app.undertone.live.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
            else if (on) { val sec by produceState(0, s.since) { while (true) { value = ((SystemClock.elapsedRealtime() - s.since) / 1000).toInt(); delay(1000) } }; Text(clock(sec), Modifier.padding(end = 12.dp).align(Alignment.Bottom), style = MaterialTheme.typography.titleMedium) }
        }
        if (on) Row(Modifier.fillMaxWidth().padding(start = Gutter, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Traces(app.live.scope, voice.name, lookOf(voice).let { if (it.hair.luminance() > .4f) it.lip else it.hair }, Modifier.weight(1f))
            Row(Modifier.padding(start = 8.dp).clip(CircleShape).clickable(onClickLabel = "Change the speed settings") { nav.tuning = true }.padding(horizontal = 12.dp, vertical = 14.dp).semantics(mergeDescendants = true) { contentDescription = "Phone load" }, verticalAlignment = Alignment.CenterVertically) { Icn(R.drawable.ic_gauge, size = 22.dp); Text("${(s.load * 100 + .5f).toInt()}%", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium) }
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

/** The last three seconds twice: what you said on top, and below it what the others hear. */
@Composable private fun Traces(scope: Scope, name: String, ink: Color, modifier: Modifier) {
    var at by remember { mutableLongStateOf(scope.written) }; LaunchedEffect(scope) { while (true) withFrameNanos { at = scope.written } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.widthIn(max = 72.dp)) { for (l in listOf("You", name)) Text(l, Modifier.height(26.dp).wrapContentHeight(), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        Canvas(Modifier.weight(1f).padding(start = 12.dp).height(52.dp)) {
            val n = 46; val per = 4; val step = size.width / n; val w = step * .56f; val end = at / per; val lane = size.height / 2
            for (k in 0..1) for (i in 0 until n) {
                var top = 0f; val g = end - n + i; if (g >= 0) for (col in 0 until per) top = maxOf(top, loudness(scope.lanes[k], ((g * per + col) % Scope.WIDTH).toInt()))
                val h = (top * lane * .9f).coerceAtLeast(w); drawRoundRect(if (k == 0) Color.Black.copy(alpha = .42f) else ink, Offset(i * step, lane * k + (lane - h) / 2), Size(w, h), CornerRadius(w / 2))
            }
        }
    }
}

@Composable fun TuneScreen(app: App, onAbout: () -> Unit, onBack: () -> Unit) {
    val set = app.settings; val scope = rememberCoroutineScope(); val c = MaterialTheme.colorScheme
    var t by remember { mutableStateOf(set.tuning) }; var loads by remember { mutableStateOf(set.loads) }; var undo by remember { mutableStateOf<Settings.Tuning?>(null) }; var testing by remember { mutableStateOf<Float?>(null) }
    val live by app.live.state.collectAsStateWithLifecycle(); val off = live.phase == Live.Phase.Off
    fun apply(n: Settings.Tuning) { val cores = n.threads != t.threads; t = n; set.tuning = n; app.live.retune(); if (cores) scope.launch(Dispatchers.Default) { app.engine.cores(n.threads) } }
    fun change(n: Settings.Tuning) { undo = null; apply(n) }
    fun percent(v: Float) = "${(v * 100 + .5f).toInt()}%"
    val fresh = set.fresh.let { if (off) it else it.copy(threads = t.threads) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Head("Tune", onBack) { val back = undo; if (back != null) Key("Undo reset", { apply(back); undo = null }) else Key("Reset", { val was = t; apply(fresh); undo = was }, icon = R.drawable.ic_reset, enabled = t != fresh && testing == null) }
        Sub("Your delivery", Modifier.offset(y = (-14).dp))
        Fader("Melody", "Follows the rise and fall of your speech. Very high settings can sound a little rough.", t.melody, 0f..1f, ::percent, { change(t.copy(melody = it)) }); Spacer(Modifier.height(24.dp))
        Fader("Energy", "Keeps whispers quiet and shouts loud.", t.expression, 0f..1f, ::percent, { change(t.copy(expression = it)) }); Spacer(Modifier.height(24.dp))
        Fader("Pitch", "In semitones. 0 is the voice's own pitch and sounds most natural.", t.pitch, -4f..4f, { if (it == 0f) "0" else "%+.0f".format(it) }, { change(t.copy(pitch = it)) }, 7)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).toggleable(t.gate, role = Role.Switch) { change(t.copy(gate = it)) }.padding(horizontal = Gutter, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) { Text("Silence between words", style = MaterialTheme.typography.titleLarge); Text("Cuts room noise whenever you stop talking.", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
            Switch(t.gate, null)
        }

        Sub("Speed on this phone")
        val load = if (live.phase == Live.Phase.On) live.load else loads.getOrNull(t.steps - 1)
        when {
            testing != null -> { Words("Trying out what this phone can do. This takes a moment."); Meter(testing ?: 0f, Modifier.padding(horizontal = Gutter, vertical = 18.dp)) }
            load == null -> Words("Not tested yet. Run the test, and Undertone picks what suits your phone. You can still change it yourself below.")
            else -> {
                Load(load, Modifier.padding(horizontal = Gutter, vertical = 6.dp))
                Words(when { load < Settings.SMOOTH -> "Smooth. Making a second of speech takes this phone %.2f seconds.".format(load); load < .95f -> "Tight. It works, but may cut out when the phone is busy. Try a faster quality."; else -> "Too slow to talk live. Choose a faster quality, or use Convert, which can take its time." })
            }
        }
        Keys(Modifier.padding(top = 16.dp, bottom = 10.dp)) { Key(if (!off) "Stop the live voice to test" else if (loads.isEmpty()) "Test this phone" else "Test again", { testing = 0f; undo = null; scope.launch { runCatching { withContext(Dispatchers.Default) { app.engine.tune { testing = it } } }; t = set.tuning; loads = set.loads; testing = null } }, Modifier.weight(1f), R.drawable.ic_gauge, off && testing == null) }

        Text("Live quality", Modifier.padding(start = Gutter, end = Gutter, top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
        for ((i, o) in listOf("Fastest" to "For older or busy phones.", "Balanced" to "Close to the best, with time to spare.", "Best" to "The cleanest sound. Needs a fast phone.").withIndex())
            Option(o.first, if (loads.isNotEmpty() && set.bestSteps == i + 1) "Suits this phone. " + o.second else o.second, t.steps == i + 1, loads.getOrNull(i)?.let(::percent)) { change(t.copy(steps = i + 1)) }
        Spacer(Modifier.height(18.dp))
        if (app.engine.cores.last > 1) { Fader("Processor cores", if (off) "More is often faster, but can make other apps slower. Lower it if a game stutters." else "Stop the live voice to change this.", t.threads.toFloat(), 1f..app.engine.cores.last.toFloat(), { "%.0f".format(it) }, { change(t.copy(threads = (it + .5f).toInt())) }, app.engine.cores.last - 2, enabled = off); Spacer(Modifier.height(24.dp)) }
        Fader("Extra delay in other apps", "Keeps some sound in hand, so short hiccups aren't heard. Raise it if your voice cuts out in calls.", t.cushion.toFloat(), 0f..400f, { if (it < 1f) "None" else "%.2f s".format(it / 1000) }, { change(t.copy(cushion = (it / 50 + .5f).toInt() * 50)) }, 7)
        Spacer(Modifier.height(24.dp)); Link("Privacy, limits and credits", null, onClick = onAbout); Spacer(Modifier.height(28.dp))
    }
}

/** How hard the phone has to work. Past the notch there's too little to spare for a busy moment. */
@Composable private fun Load(load: Float, modifier: Modifier) = Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
    val c = MaterialTheme.colorScheme; val ink = if (load < Settings.SMOOTH) c.onSurface else c.onErrorContainer
    Text("${(load * 100 + .5f).toInt()}%", Modifier.widthIn(min = 96.dp).padding(end = 14.dp), style = MaterialTheme.typography.headlineLarge, color = ink, maxLines = 1)
    Canvas(Modifier.weight(1f).height(26.dp)) {
        val h = 14.dp.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2); val x = size.width * Settings.SMOOTH
        drawRoundRect(c.surfaceContainerHighest, Offset(0f, y), Size(size.width, h), r); drawRoundRect(ink, Offset(0f, y), Size(size.width * load.coerceIn(.04f, 1f), h), r)
        drawRoundRect(c.background, Offset(x - 4.dp.toPx(), 0f), Size(8.dp.toPx(), size.height)); drawRoundRect(c.onSurface, Offset(x - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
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
        "Credits" to "Voice model: MeanVC2 by ASLP-lab, converted by kiarina, Apache 2.0. Voice learning: a speaker encoder built on WavLM and UniSpeech, CC BY-SA 3.0. Music removal: Spleeter by Deezer, MIT, converted by the sherpa-onnx project. The built-in voices and the line they speak come from LibriSpeech, CC BY 4.0. Icons: Lucide, ISC. Lettering: Gabarito by Naipe Foundry, SIL Open Font License. Rewriting apps: smali by Ben Gruver and Google, BSD, and apksig from the Android Open Source Project, Apache 2.0.",
    )) { Sub(title); Words(text) }
    Spacer(Modifier.height(32.dp))
}
