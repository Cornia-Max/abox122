package app.undertone.ui

import android.content.Intent
import android.os.SystemClock
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.WindowManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.MainActivity
import app.undertone.R
import app.undertone.data.ClipStore
import app.undertone.data.Voice
import app.undertone.live.Live
import app.undertone.live.Studio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable fun ConvertScreen(app: App, live: Live.State) {
    val s by app.studio.state.collectAsStateWithLifecycle(); val clips by app.clips.clips.collectAsStateWithLifecycle(); val voices by app.voices.voices.collectAsStateWithLifecycle()
    val voice = voices.firstOrNull { it.id == live.voiceId } ?: app.voices[null]; val activity = LocalActivity.current; val c = MaterialTheme.colorScheme
    val withMic = rememberMic(app); val off = live.phase == Live.Phase.Off
    // Some phones label MP3s and videos oddly, so every file can be picked and the app checks what's inside.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) app.studio.load(u, (activity as MainActivity).fileName(u)) }
    AskToNotify(app, s.converting != null)
    var choosing by remember { mutableStateOf(false) }; var open by remember { mutableStateOf<String?>(null) }; var watching by remember { mutableStateOf<ClipStore.Clip?>(null) }
    LaunchedEffect(s.done) { s.done?.let { open = it.path } }
    DisposableEffect(s.converting != null) { val w = activity?.window; if (s.converting != null) w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Head("Convert") }
        item {
            val src = s.source
            when {
                s.recording -> Column { Text(clock(s.seconds), Modifier.padding(horizontal = Gutter), style = MaterialTheme.typography.displayLarge); Meter(s.level, Modifier.padding(horizontal = Gutter, vertical = 18.dp)); Keys { Key("Stop recording", app.studio::stopCapture, Modifier.weight(1f), R.drawable.ic_stop, tone = Tone.Ink) } }
                s.reading != null -> Column { Words("Reading your file"); Meter(s.reading ?: 0f, Modifier.padding(horizontal = Gutter, vertical = 18.dp)); Keys { Key("Cancel", app.studio::discard, Modifier.weight(1f)) } }
                src != null -> Loaded(app, s, src, voice) { choosing = true }
                else -> Column {
                    val pose by rememberSpeaking(app, voice.id)
                    Row(Modifier.fillMaxWidth().background(lookOf(voice).skin).height(IntrinsicSize.Min).clickable(onClickLabel = "Choose another voice") { choosing = true }, verticalAlignment = Alignment.CenterVertically) {
                        Face(lookOf(voice), Modifier.width(150.dp).height(172.dp), { pose })
                        Text("Give ${voice.name} a video or sound file", Modifier.weight(1f).padding(start = 6.dp, end = Gutter, top = 16.dp, bottom = 16.dp), style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color.Black)
                    }
                    Spacer(Modifier.height(18.dp)); Words("You get it back in ${voice.name}'s voice. Videos stay videos.")
                    Keys(Modifier.padding(top = 18.dp)) { Key("Choose a file", { pick.launch(arrayOf("*/*")) }, Modifier.weight(1.6f), R.drawable.ic_upload, tone = Tone.Ink); Key("Record", { withMic(app.studio::record) }, Modifier.weight(1f), R.drawable.ic_mic, off) }
                    Text("Best with one person talking. Music and background sound aren't kept.", Modifier.padding(horizontal = Gutter, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                }
            }
        }
        s.note?.let { n -> item { Problem(n, Modifier.padding(top = 14.dp), app.studio::clearNote) } }
        if (clips.isNotEmpty()) item { Sub("Converted") }
        items(clips, { it.file.path }) { k -> ClipRow(app, s, k, open == k.file.path, { open = if (open == k.file.path) null else k.file.path }) { watching = k } }
    }
    if (choosing) VoiceSheet(app, voices, voice.id, { choosing = false }) { app.live.choose(it) }
    watching?.let { k -> Player(k) { watching = null } }
}

@Composable private fun Loaded(app: App, s: Studio.State, src: Studio.Source, voice: Voice, choose: () -> Unit) = Column {
    val c = MaterialTheme.colorScheme; val working = s.converting != null
    Row(Modifier.padding(start = Gutter, end = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        src.frame?.let { Image(it.asImageBitmap(), null, Modifier.padding(end = 14.dp).size(56.dp).clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop) }
        Column(Modifier.weight(1f)) { Text(src.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${if (src.videoType != null) "Video" else "Sound"}, ${clock(src.seconds)}${app.settings.loads.lastOrNull()?.takeIf { !working }?.let { ", takes ${span((src.seconds * it).toInt())}" }.orEmpty()}", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
        if (!working) { Playing(app, "source", "the original") { app.studio.playSource() }; IconButton(app.studio::discard) { Icn(R.drawable.ic_close, "Remove this file") } }
    }
    Eaten(src.before, s.converting, lookOf(voice), Modifier.fillMaxWidth().height(148.dp).padding(horizontal = Gutter).semantics { contentDescription = "Picture of the clip"; if (working) progressBarRangeInfo = ProgressBarRangeInfo(s.converting ?: 0f, 0f..1f) })
    if (working) {
        val done = s.converting ?: 0f; val spent = (SystemClock.elapsedRealtime() - s.began) / 1000f; val left = if (done > .04f && spent > 3) (spent * (1 - done) / done).toInt() else null
        Text("${(done * 100).toInt()}% now ${voice.name}${left?.let { ", " + soon(it) }.orEmpty()}", Modifier.padding(start = Gutter, end = Gutter, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
        Words("You can open another app or turn the screen off. It carries on.", Modifier.padding(bottom = 16.dp))
        Keys { Key("Cancel", app.studio::discard, Modifier.weight(1f)) }
    } else Keys(Modifier.padding(top = 16.dp)) { Key("Convert to ${voice.name}", { app.studio.convert(voice) }, Modifier.weight(1.7f), tone = Tone.Ink); Key("Change", choose, Modifier.weight(1f)) }
}

@Composable private fun ClipRow(app: App, s: Studio.State, k: ClipStore.Clip, open: Boolean, toggle: () -> Unit, watch: () -> Unit) {
    val activity = LocalActivity.current; val c = MaterialTheme.colorScheme; val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(k.type)) { u -> if (u != null) scope.launch(Dispatchers.IO) { runCatching { app.contentResolver.openOutputStream(u)!!.use { o -> k.file.inputStream().use { it.copyTo(o) } } } } }
    Column(Modifier.background(if (open) c.surfaceContainerLow else c.background)) {
        Surface(toggle, Modifier.fillMaxWidth().semantics { stateDescription = if (open) "Expanded" else "Collapsed" }, color = androidx.compose.ui.graphics.Color.Transparent) {
            Row(Modifier.heightIn(min = 76.dp).padding(start = Gutter, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                k.frame?.let { Image(it.asImageBitmap(), null, Modifier.padding(end = 14.dp).size(56.dp).clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop) } ?: app.voices.voices.collectAsState().value.firstOrNull { it.name == k.voice }?.let { v -> val pose by rememberSpeaking(app, v.id); Face(lookOf(v), Modifier.padding(end = 14.dp).size(56.dp).clip(CircleShape), { pose }) }
                Column(Modifier.weight(1f).padding(vertical = 10.dp)) { Text(k.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${k.voice}, ${clock(k.seconds)}, ${Formatter.formatShortFileSize(app, k.bytes)}, ${DateUtils.getRelativeTimeSpanString(k.made, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString().replaceFirstChar(Char::lowercase)}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
                Playing(app, k.file.path, k.title) { if (k.isVideo) { app.studio.stopPlaying(); watch() } else app.studio.play(k) }
            }
        }
        if (open) Keys(Modifier.padding(bottom = 14.dp)) {
            Key("Share", { val u = FileProvider.getUriForFile(app, "app.undertone.voice.files", k.file, k.shareName); activity?.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(k.type).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }, Modifier.weight(1f), R.drawable.ic_share)
            Key("Save", { save.launch(k.shareName) }, Modifier.weight(1f), R.drawable.ic_save)
            Key("Delete", { if (s.playing == k.file.path) app.studio.stopPlaying(); app.clips.delete(k) }, Modifier.weight(1f), R.drawable.ic_trash)
        }
    }
}

@Composable private fun Player(k: ClipStore.Clip, close: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).safeDrawingPadding(), Alignment.Center) {
        AndroidView({ x -> VideoView(x).apply { setVideoPath(k.file.path); setMediaController(MediaController(x).also { it.setAnchorView(this) }); setOnPreparedListener { start() } } }, Modifier.fillMaxWidth(), onRelease = { it.stopPlayback() })
        IconButton(close, Modifier.align(Alignment.TopEnd).padding(8.dp)) { Icn(R.drawable.ic_close, "Close video", tint = androidx.compose.ui.graphics.Color.White) }
    }
}
