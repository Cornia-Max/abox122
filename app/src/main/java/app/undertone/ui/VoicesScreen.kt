package app.undertone.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.MainActivity
import app.undertone.R
import app.undertone.clone.CloneJob
import app.undertone.clone.VoiceCloner
import app.undertone.clone.Stage
import app.undertone.data.*
import app.undertone.live.Live
import kotlinx.coroutines.launch

/** A wall of faces. Tap one to become it. */
@Composable fun VoicesScreen(app: App, live: Live.State, nav: Nav) {
    val voices by app.voices.voices.collectAsStateWithLifecycle(); val c = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf<Voice?>(null) }; var blending by remember { mutableStateOf(false) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize()) {
        item(span = { GridItemSpan(maxLineSpan) }) { Head("Voices") }
        item { val step by app.clone.step.collectAsStateWithLifecycle(); val far = remember(step) { app.clone.overall(step) }
            if (step == CloneJob.Step.Idle) Maker("Clone a voice", { nav.cloning = true }) { Icn(R.drawable.ic_plus, size = 60.dp, tint = c.onSurface) }
            else Maker(when (step) { is CloneJob.Step.Recording -> "Recording"; is CloneJob.Step.Done -> "Name it"; is CloneJob.Step.Working -> "Learning, ${(far * 100).toInt()}%"; else -> "On hold" }, { nav.cloning = true }) { Forming(lookOf(app.clone.id), far, Modifier.size(104.dp).clip(CircleShape)) } }
        item { Maker("Blend two", { blending = true }) { val a = lookOf(voices.last()); val b = lookOf(voices[(voices.size - 5).coerceAtLeast(0)])
            Row(Modifier.size(104.dp).clip(CircleShape)) { for ((n, l) in listOf(a, b).withIndex()) Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) { Face(l, Modifier.requiredSize(104.dp).offset(x = if (n == 0) 26.dp else (-26).dp)) } } } }
        gridItems(voices, { it.id }) { v ->
            val here = v.id == live.voiceId; val pose by rememberSpeaking(app, v.id); val l = lookOf(v)
            Box(Modifier.aspectRatio(.86f).selectable(here, role = Role.RadioButton) { app.live.choose(v) }) {
                Face(l, Modifier.fillMaxSize(), { pose }, .1f)
                CompositionLocalProvider(LocalContentColor provides Color.Black) {
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(l.skin).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(top = 4.dp, bottom = 8.dp)) { Text(v.name, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(v.about, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (v.kind != Kind.BuiltIn) IconButton({ editing = v }, Modifier.width(40.dp)) { Icn(R.drawable.ic_edit, "Rename or delete ${v.name}", size = 22.dp) }
                        Playing(app, v.id, v.name) { app.studio.preview(v) }
                    }
                    if (here) Row(Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black, CircleShape).padding(start = 9.dp, end = 13.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) { Icn(R.drawable.ic_check, tint = Color.White, size = 18.dp); Text("You", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = Color.White) }
                }
            }
        }
    }
    editing?.let { v -> EditDialog(app, v, live) { editing = null } }
    if (blending) BlendSheet(app, voices) { blending = false }
}
@Composable private fun Maker(title: String, onClick: () -> Unit, picture: @Composable () -> Unit) = Surface(onClick, Modifier.aspectRatio(.86f), color = MaterialTheme.colorScheme.surfaceContainer) {
    Box { Box(Modifier.fillMaxSize().padding(bottom = 40.dp), Alignment.Center) { picture() }; Text(title, Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = 13.dp), style = MaterialTheme.typography.titleLarge) }
}

@Composable private fun EditDialog(app: App, v: Voice, live: Live.State, close: () -> Unit) {
    var name by remember { mutableStateOf(v.name) }; var sure by remember { mutableStateOf(false) }; val c = MaterialTheme.colorScheme
    AlertDialog(close, containerColor = c.background, confirmButton = { TextButton({ if (sure) { if (live.voiceId == v.id) app.live.choose(app.voices[null]); app.voices.delete(v.id); app.previews.drop(v.id) } else app.voices.rename(v.id, name); close() }) { Text(if (sure) "Delete voice" else "Save", style = MaterialTheme.typography.labelLarge, color = if (sure) c.onErrorContainer else c.primary) } },
        dismissButton = { TextButton({ sure = !sure }) { Text(if (sure) "Keep it" else "Delete", style = MaterialTheme.typography.labelLarge) } },
        title = { Text(if (sure) "Delete ${v.name}?" else "Rename voice", style = MaterialTheme.typography.headlineSmall) },
        text = { if (sure) Text("You'd need the original clip to make it again.", style = MaterialTheme.typography.bodyLarge) else NameField(name) { name = it } })
}
@Composable private fun NameField(name: String, hint: String = "", modifier: Modifier = Modifier, set: (String) -> Unit) = OutlinedTextField(name, { set(it.take(24)) }, modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") }, placeholder = { Text(hint) },
    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest))

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun BlendSheet(app: App, voices: List<Voice>, close: () -> Unit) {
    var a by remember { mutableStateOf(voices.first()) }; var b by remember { mutableStateOf(voices.last()) }; var t by remember { mutableFloatStateOf(.5f) }; var name by remember { mutableStateOf("") }
    val mix = remember(a, b, t) { Voice("mix", "Blend", "", Kind.Blended, blend(a, b, t)) }; val key = "mix ${a.id} ${b.id} $t"; val scope = rememberCoroutineScope()
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.background, dragHandle = null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp)) {
            Sub("Blend two voices")
            Row(Modifier.fillMaxWidth().padding(horizontal = Gutter), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Face(lookOf(a), Modifier.size(76.dp).clip(CircleShape)); Face(mix(lookOf(a), lookOf(b), t), Modifier.size(136.dp).clip(CircleShape)); Face(lookOf(b), Modifier.size(76.dp).clip(CircleShape))
            }
            Keys(Modifier.padding(top = 16.dp)) { Pick(voices, a, Modifier.weight(1f)) { a = it }; Pick(voices, b, Modifier.weight(1f)) { b = it } }
            Spacer(Modifier.height(16.dp))
            Fader("Balance", "The result is a voice that belongs to nobody.", t, .1f..0.9f, { "${100 - (it * 100 + .5f).toInt()} to ${(it * 100 + .5f).toInt()}" }, { t = it }, 7)
            NameField(name, "${a.name} and ${b.name}", Modifier.padding(horizontal = Gutter, vertical = 16.dp)) { name = it }
            Keys {
                Key("Save blend", { app.studio.stopPlaying(); val part = 100 - (t * 100 + .5f).toInt(); val v = app.voices.add(name.ifBlank { "${a.name} and ${b.name}" }, "$part% ${a.name}, ${100 - part}% ${b.name}", Kind.Blended, mix.embedding, listOf(a.id, b.id), t); app.scope.launch { app.previews.make(v) }; close() }, Modifier.weight(1.6f), enabled = a.id != b.id, tone = Tone.Ink)
                Key("Listen", { app.studio.toggle(key) { app.previews.draft(mix).audio } }, Modifier.weight(1f), app.studio.state.collectAsState().value.let { if (it.playing == key) R.drawable.ic_stop else R.drawable.ic_play }, enabled = a.id != b.id)
            }
        }
    }
}
@Composable private fun Pick(voices: List<Voice>, v: Voice, modifier: Modifier, on: (Voice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Key(v.name, { open = true }, Modifier.fillMaxWidth())
        DropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.background) { for (x in voices) DropdownMenuItem({ Text(x.name, style = MaterialTheme.typography.titleLarge) }, { on(x); open = false }) }
    }
}

/** A voice that is still being learned: a blank face that fills up with its colour, and wakes once it can speak. */
@Composable fun Forming(l: Look, far: Float, modifier: Modifier, pose: () -> Pose = { Asleep }) {
    val c = MaterialTheme.colorScheme; val blank = Look(c.surfaceContainerHighest, c.outline, c.outline, l.cut, l.eyes, l.brow, l.nose, l.mouth, l.beard, l.glasses, l.moustache); val at by animateFloatAsState(far, tween(600), label = "far")
    Canvas(modifier.clipToBounds()) {
        val u = minOf(size.width / 100f, size.height / 104f); val mid = Offset(size.width / 2, size.height / 2 + 3 * u); val line = size.height * (1 - at)
        clipRect(bottom = line) { drawRect(blank.skin); face(blank, pose(), mid, u) }
        clipRect(top = line) { drawRect(l.skin); face(l, pose(), mid, u) }
    }
}

@Composable fun CloneScreen(app: App, close: () -> Unit) {
    val step by app.clone.step.collectAsStateWithLifecycle(); val activity = LocalActivity.current; val c = MaterialTheme.colorScheme; val look = remember(step::class) { lookOf(app.clone.id) }
    var who by remember { mutableIntStateOf(-1) }; var ask by remember { mutableStateOf(false) }; var sure by remember { mutableStateOf(false) }; val withMic = rememberMic(app); val far = remember(step) { app.clone.overall(step) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) app.clone.fromFile(u, (activity as MainActivity).fileName(u)) }
    val given = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) app.clone.carryOn(u) }
    AskToNotify(app, step is CloneJob.Step.Working)
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        Head("Clone a voice", { app.clone.stopRecording(); close() })
        when (val s = step) {
            CloneJob.Step.Idle -> {
                Text("Whose voice is it?", Modifier.padding(horizontal = Gutter, vertical = 8.dp), style = MaterialTheme.typography.headlineSmall)
                for ((i, o) in listOf("Mine" to "I'm the person speaking in the clip.", "Someone who agreed" to "An adult who told me I can clone their voice.").withIndex()) Option(o.first, o.second, who == i) { who = i; ask = false }
                if (ask) Problem("First say whose voice this is.", Modifier.padding(top = 14.dp))
                Sub("Add the voice"); Words("Use any sound or video file, up to an hour. 30 seconds of clear speech is enough. With a longer clip, Undertone picks out the clearest moments. Music is taken out first. Talking works far better than singing.")
                Keys(Modifier.padding(top = 18.dp)) { Key("Choose a file", { if (who < 0) ask = true else pick.launch(arrayOf("*/*")) }, Modifier.weight(1.6f), R.drawable.ic_upload, tone = Tone.Ink); Key("Record", { if (who < 0) ask = true else withMic(app.clone::record) }, Modifier.weight(1f), R.drawable.ic_mic) }
                val (have, all) = app.clone.fetched
                Text((if (!app.clone.needsDownload) "" else if (have > 0) "$have of $all MB of the voice tool is already here. The rest follows. " else "The first time, this downloads $all MB, so use Wi-Fi. ") + "Your clip never leaves the phone.", Modifier.padding(horizontal = Gutter, vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            is CloneJob.Step.Recording -> {
                Text(clock(s.seconds), Modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.displayLarge); Meter(s.level, Modifier.padding(horizontal = Gutter, vertical = 18.dp))
                Words(if (s.seconds < 30) "Read something aloud the way you normally talk. Aim for 30 seconds." else "That's enough. Keep going if you like.")
                Keys(Modifier.padding(top = 22.dp)) { Key("Finish", app.clone::stopRecording, Modifier.weight(1f), R.drawable.ic_stop, s.seconds >= 10, Tone.Ink) }
            }
            is CloneJob.Step.Done -> Learnt(app, s, look, close)
            else -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = Gutter), verticalAlignment = Alignment.CenterVertically) {
                    Forming(look, far, Modifier.size(132.dp).clip(CircleShape)); Text("${(far * 100).toInt()}%", Modifier.padding(start = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.displayLarge, maxLines = 1)
                }
                when (s) {
                    is CloneJob.Step.Working -> {
                        Spacer(Modifier.height(22.dp)); for (t in Stage.entries) StageRow(t, s, app.clone.fetched)
                        Words("You can leave this page, open another app or turn the screen off. Everything is saved as it goes.", Modifier.padding(top = 18.dp))
                        Keys(Modifier.padding(top = 20.dp)) { Key("Pause", app.clone::pause, Modifier.weight(1f)) }
                    }
                    is CloneJob.Step.Paused, is CloneJob.Step.Failed -> {
                        val failed = s as? CloneJob.Step.Failed; val again = failed?.again != false; Spacer(Modifier.height(22.dp))
                        if (failed != null) Problem(failed.why) else Text("On hold", Modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.headlineSmall)
                        if (again) { val (have, all) = app.clone.fetched
                            Words(if ((s as? CloneJob.Step.Paused)?.made == true) "The voice is learned. It only needs a name." else "Nothing is lost. Your clip${if (!app.clone.needsDownload) " and the voice tool are" else if (have > 0) " and $have of $all MB are" else " is"} saved on this phone.", Modifier.padding(top = 10.dp)) }
                        Keys(Modifier.padding(top = 20.dp)) {
                            if (!again) Key("Choose another clip", app.clone::discard, Modifier.weight(1f), tone = Tone.Ink)
                            else if (sure) { Key("Delete it", { sure = false; app.clone.discard() }, Modifier.weight(1f)); Key("Keep it", { sure = false }, Modifier.weight(1f), tone = Tone.Ink) }
                            else { Key(if (failed != null) "Try again" else "Carry on", { app.clone.carryOn() }, Modifier.weight(1.6f), tone = Tone.Ink); Key("Delete", { sure = true }, Modifier.weight(1f), R.drawable.ic_trash) }
                        }
                        if (sure) Words("This deletes your clip. The voice tool stays.", Modifier.padding(top = 12.dp))
                        if (failed?.blocked == true) {
                            Sub("Get it with your browser"); Words("Browsers often get through where apps can't. Download the file there, then come back and pick it from your downloads.")
                            Keys(Modifier.padding(top = 16.dp)) { Key("Open browser", { runCatching { activity?.startActivity(Intent(Intent.ACTION_VIEW, app.clone.link.toUri())) } }, Modifier.weight(1f)); Key("Pick the file", { given.launch(arrayOf("*/*")) }, Modifier.weight(1f), R.drawable.ic_upload) }
                        }
                    }
                    else -> {}
                }
            }
        }
    }
}

/** One thing out of a few. */
@Composable fun Option(title: String, about: String, on: Boolean, note: String? = null, choose: () -> Unit) = Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = choose).padding(horizontal = Gutter, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(on, null); Column(Modifier.weight(1f).padding(start = 16.dp)) { Text(title, style = MaterialTheme.typography.titleLarge); Text(about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (note != null) Text(note, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
}

/** What is done, what is going on and what is still to come. */
@Composable private fun StageRow(t: Stage, s: CloneJob.Step.Working, fetched: Pair<Int, Int>) {
    val c = MaterialTheme.colorScheme; val now = t == s.stage; val done = t < s.stage || t == Stage.Fetching && fetched.first == fetched.second
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 9.dp), verticalAlignment = if (now) Alignment.Top else Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(if (done || now) c.onSurface else c.surfaceContainerHighest), Alignment.Center) { if (done) Icn(R.drawable.ic_check, "Done", tint = c.background, size = 18.dp) else if (now) Box(Modifier.size(10.dp).background(c.background, CircleShape)) }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(when (t) { Stage.Reading -> "Read your clip"; Stage.Separating -> "Take out the music"; Stage.Choosing -> "Find the clearest moments"; Stage.Fetching -> "Get the voice tool, once"; Stage.Learning -> "Learn the voice"; Stage.Sampling -> "Say something with it" }, style = MaterialTheme.typography.titleLarge, color = if (done || now) c.onSurface else c.onSurfaceVariant)
            if (now) {
                Meter(s.download?.let { it.have / it.bytes.toFloat() } ?: s.progress, Modifier.padding(top = 9.dp))
                s.download?.let { d -> Text(d.trouble ?: buildString { append("${d.have / 1_000_000} of ${d.bytes / 1_000_000} MB"); d.secondsLeft?.let { append(", ${soon(it)}") } }, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
            }
        }
    }
}

/** On newer phones, asks once whether progress may be shown while the app is out of sight. Nothing depends on the answer. */
@Composable fun AskToNotify(app: App, now: Boolean) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(now) { if (now && Build.VERSION.SDK_INT >= 33 && !app.settings.asked && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { app.settings.asked = true; ask.launch(Manifest.permission.POST_NOTIFICATIONS) } }
}

@Composable private fun Learnt(app: App, d: CloneJob.Step.Done, look: Look, close: () -> Unit) {
    var name by remember { mutableStateOf(d.name.take(24)) }; val l = d.learned; val playing = app.studio.state.collectAsState().value.playing == "clone"
    val pose by rememberSpeaking(d.preview.picture, playing)
    Column(Modifier.fillMaxWidth().background(look.skin)) { Face(look, Modifier.fillMaxWidth().height(210.dp), { pose }); Eaten(d.preview.picture, null, look, Modifier.fillMaxWidth().height(64.dp).padding(start = Gutter, end = Gutter, bottom = 16.dp), Color.Black) }
    val alike = d.alike >= VoiceCloner.ALIKE; Sub(if (!alike) "This one didn't come out close" else listOf("A rough likeness", "A fair likeness", "A good likeness", "A good likeness")[l.grade])
    Words(buildString {
        if (!alike) append("Undertone listened to the clone, and it doesn't sound much like the person in your clip. Singing and voice effects often cause that. A minute of them just talking comes much closer.\n\n")
        append("Learned from the best ${CloneJob.span(l.usedSeconds)} of ${CloneJob.span(l.totalSeconds)}. ")
        append(if (d.music) "The music was taken out first. " else if (l.snr >= 25) "The recording is clean. " else "There's background noise; a quieter clip would sound closer. ")
        if (l.consistency < .75f) append("The voice changes a lot through the clip. ")
        if (l.droppedOthers) append("Moments that sounded like someone else were left out.")
    }.trim())
    NameField(name, "", Modifier.padding(horizontal = Gutter, vertical = 20.dp)) { name = it }
    Keys { Key("Save voice", { app.studio.stopPlaying(); app.live.choose(app.clone.save(d, name)); close() }, Modifier.weight(1.6f), tone = Tone.Ink); Key("Listen", { app.studio.preview("clone", d.preview) }, Modifier.weight(1f), if (playing) R.drawable.ic_stop else R.drawable.ic_play) }
    if (d.music) Keys(Modifier.padding(top = 10.dp)) { val on = app.studio.state.collectAsState().value.playing == "cleaned"; Key("Hear your clip without the music", app.studio::playCleaned, Modifier.weight(1f), if (on) R.drawable.ic_stop else R.drawable.ic_play) }
    if (!alike) Keys(Modifier.padding(top = 10.dp)) { Key("Try another clip", { app.studio.stopPlaying(); app.clone.discard() }, Modifier.weight(1f)) }
}
