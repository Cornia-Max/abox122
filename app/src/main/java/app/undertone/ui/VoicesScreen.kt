package app.undertone.ui

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.MainActivity
import app.undertone.R
import app.undertone.clone.CloneJob
import app.undertone.data.*
import app.undertone.live.Live
import kotlinx.coroutines.launch

/** A wall of faces. Tap one to become it. */
@Composable fun VoicesScreen(app: App, live: Live.State, nav: Nav) {
    val voices by app.voices.voices.collectAsStateWithLifecycle(); val c = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf<Voice?>(null) }; var blending by remember { mutableStateOf(false) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize()) {
        item(span = { GridItemSpan(maxLineSpan) }) { Head("Voices") }
        item { Maker("Clone a voice", { nav.cloning = true }) { Icn(R.drawable.ic_plus, size = 60.dp, tint = c.onSurface) } }
        item { Maker("Blend two", { blending = true }) { val a = lookOf(voices.last()); val b = lookOf(voices[(voices.size - 5).coerceAtLeast(0)])
            Row(Modifier.size(104.dp).clip(CircleShape)) { for ((n, l) in listOf(a, b).withIndex()) Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) { Face(l, Modifier.requiredSize(104.dp).offset(x = if (n == 0) 26.dp else (-26).dp)) } } } }
        gridItems(voices, { it.id }) { v ->
            val here = v.id == live.voiceId; val pose by rememberSpeaking(app, v.id); val l = lookOf(v)
            Box(Modifier.aspectRatio(.92f).selectable(here, role = Role.RadioButton) { app.live.choose(v) }) {
                Face(l, Modifier.fillMaxSize(), { pose }, .08f)
                CompositionLocalProvider(LocalContentColor provides Color.Black) {
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(l.skin).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(v.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
@Composable private fun Maker(title: String, onClick: () -> Unit, picture: @Composable () -> Unit) = Surface(onClick, Modifier.aspectRatio(.92f), color = MaterialTheme.colorScheme.surfaceContainer) {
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

@Composable fun CloneScreen(app: App, close: () -> Unit) {
    val step by app.clone.step.collectAsStateWithLifecycle(); val activity = LocalActivity.current; val c = MaterialTheme.colorScheme
    var who by remember { mutableIntStateOf(-1) }; var ask by remember { mutableStateOf(false) }; val withMic = rememberMic(app)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) app.clone.fromFile(u, (activity as MainActivity).fileName(u)) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        Head("Clone a voice", { app.clone.reset(); close() })
        when (val s = step) {
            CloneJob.Step.Idle -> {
                Text("Whose voice is it?", Modifier.padding(horizontal = Gutter, vertical = 8.dp), style = MaterialTheme.typography.headlineSmall)
                for ((i, o) in listOf("Mine" to "I'm the person speaking in the clip.", "Someone who agreed" to "An adult who told me I can clone their voice.").withIndex()) {
                    Row(Modifier.fillMaxWidth().selectable(who == i, role = Role.RadioButton) { who = i; ask = false }.padding(horizontal = Gutter, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(who == i, null); Column(Modifier.padding(start = 16.dp)) { Text(o.first, style = MaterialTheme.typography.titleLarge); Text(o.second, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) } }
                }
                if (ask) Problem("First say whose voice this is.", Modifier.padding(top = 14.dp))
                Sub("Add the voice"); Words("Use any sound or video file, up to an hour. 30 seconds of clear speech is enough. With a longer clip, Undertone picks out the cleanest moments.")
                Keys(Modifier.padding(top = 18.dp)) { Key("Choose a file", { if (who < 0) ask = true else pick.launch(arrayOf("*/*")) }, Modifier.weight(1.6f), R.drawable.ic_upload, tone = Tone.Ink); Key("Record", { if (who < 0) ask = true else withMic(app.clone::record) }, Modifier.weight(1f), R.drawable.ic_mic) }
                if (app.clone.needsDownload) Text("The first time, this downloads 387 MB, so use Wi-Fi. Your clip never leaves the phone.", Modifier.padding(horizontal = Gutter, vertical = 16.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            is CloneJob.Step.Recording -> {
                Text(clock(s.seconds), Modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.displayLarge); Meter(s.level, Modifier.padding(horizontal = Gutter, vertical = 18.dp))
                Words(if (s.seconds < 30) "Read something aloud the way you normally talk. Aim for 30 seconds." else "That's enough. Keep going if you like.")
                Keys(Modifier.padding(top = 22.dp)) { Key("Finish", app.clone::stopRecording, Modifier.weight(1f), R.drawable.ic_stop, s.seconds >= 10, Tone.Ink) }
            }
            is CloneJob.Step.Working -> { Text("${(s.progress * 100).toInt()}%", Modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.displayLarge); Meter(s.progress, Modifier.padding(horizontal = Gutter, vertical = 18.dp)); Words(s.what); Keys(Modifier.padding(top = 22.dp)) { Key("Cancel", app.clone::reset, Modifier.weight(1f)) } }
            is CloneJob.Step.Failed -> { Problem(s.why); Keys(Modifier.padding(top = 20.dp)) { Key("Try another clip", app.clone::reset, Modifier.weight(1f), tone = Tone.Ink) } }
            is CloneJob.Step.Done -> Learnt(app, s, close)
        }
    }
}

@Composable private fun Learnt(app: App, d: CloneJob.Step.Done, close: () -> Unit) {
    var name by remember { mutableStateOf(d.name.take(24)) }; val l = d.learned; val playing = app.studio.state.collectAsState().value.playing == "clone"
    // Nobody has a face until the voice is saved, so this one is still a blank.
    Eaten(d.preview.picture, null, lookOf(app.voices[null]), Modifier.fillMaxWidth().height(120.dp).padding(horizontal = Gutter))
    Sub(listOf("Expect a rough likeness", "Expect a fair likeness", "Expect a good likeness", "A great clip to learn from")[l.grade])
    Words(buildString {
        append("Learned from the best ${CloneJob.span(l.usedSeconds)} of ${CloneJob.span(l.totalSeconds)}. ")
        append(if (l.snr >= 25) "The recording is clean. " else "There's background noise; a quieter clip would sound closer. ")
        if (l.consistency < .75f) append("The voice changes a lot through the clip. ")
        if (l.droppedOthers) append("Moments that sounded like someone else were left out.")
    }.trim())
    NameField(name, "", Modifier.padding(horizontal = Gutter, vertical = 20.dp)) { name = it }
    Keys { Key("Save voice", { app.studio.stopPlaying(); app.live.choose(app.clone.save(d, name)); close() }, Modifier.weight(1.6f), tone = Tone.Ink); Key("Listen", { app.studio.preview("clone", d.preview) }, Modifier.weight(1f), if (playing) R.drawable.ic_stop else R.drawable.ic_play) }
}
