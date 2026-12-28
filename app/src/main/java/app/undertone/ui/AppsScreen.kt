package app.undertone.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.R
import app.undertone.calls.CallSite
import app.undertone.data.Voice
import app.undertone.link.Links
import app.undertone.live.Live
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every app on the phone that uses the microphone, and which of them have the voice. */
@Composable fun AppsScreen(app: App, live: Live.State, voice: Voice, nav: Nav) {
    val apps by app.links.apps.collectAsStateWithLifecycle(); val c = MaterialTheme.colorScheme; val withMic = rememberMic(app); val context = LocalContext.current
    var open by remember { mutableStateOf<String?>(null) }; var web by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { app.links.refresh() }
    fun call(s: CallSite) = withMic { app.studio.stopPlaying(); nav.call = s }
    val (ready, others) = apps.orEmpty().partition { it.stage != Links.Stage.Original }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
        item { Head("Apps") }
        if (ready.isNotEmpty()) {
            // Only once one of them really has the voice.
            if (ready.any { it.stage == Links.Stage.Ready }) item { Row(Modifier.fillMaxWidth().background(if (live.inApps) lookOf(voice).skin else c.surfaceContainer).toggleable(live.inApps, role = Role.Switch, onValueChange = app.live::inApps).padding(start = 14.dp, end = Gutter, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val ink = if (live.inApps) Color.Black else c.onSurface
                Face(lookOf(voice), Modifier.size(64.dp).clip(CircleShape), { if (live.inApps) Pose() else Asleep })
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { Text(if (live.inApps) "You're ${voice.name} in these apps" else "These apps hear your own voice", style = MaterialTheme.typography.titleLarge, color = ink) }
                Switch(live.inApps, null, colors = SwitchDefaults.colors(checkedTrackColor = Color.Black, checkedThumbColor = Color.White, uncheckedTrackColor = c.surfaceContainer))
            } }
            items(ready, { it.id }) { AppRow(app, it) { open = it.id } }
            item { Sub("Add another") }
        } else item { Words("Pick an app and people in it hear ${voice.name} instead of you."); Spacer(Modifier.height(10.dp)) }
        when { apps == null -> item { Words("Looking through your apps") }; others.isEmpty() && ready.isEmpty() -> item { Words("None of the apps on this phone use the microphone. Install the one you want to talk in, then come back.") } }
        items(others, { it.id }) { AppRow(app, it) { open = it.id } }
        item { Sub("Without changing any app"); Words("These open inside Undertone, so there's nothing to set up."); Spacer(Modifier.height(8.dp)) }
        item { Link("Discord website", "Sign in and join a voice channel.") { call(CallSite.Discord) }; Link("Jitsi Meet", "Free group calls with a link.") { call(CallSite.Jitsi) }; Link("Another website", "Any calling site that works in a browser.") { web = true }; Link("Test call", "Hear yourself the way others will. Wear headphones.") { call(CallSite.Test) } }
    }
    apps?.find { it.id == open }?.let { e -> AppSheet(app, e, voice, { open = null }) { runCatching { context.startActivity(it) } } }
    if (web) WebDialog({ web = false }) { web = false; call(it) }
}

@Composable private fun rememberIcon(id: String): ImageBitmap? { val pm = LocalContext.current.packageManager
    return produceState<ImageBitmap?>(null, id) { value = withContext(Dispatchers.IO) { runCatching { pm.getApplicationIcon(id).toBitmap(144, 144).asImageBitmap() }.getOrNull() } }.value }
@Composable private fun AppIcon(id: String, modifier: Modifier) { val i = rememberIcon(id); if (i != null) Image(i, null, modifier) else Box(modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainer)) }

@Composable private fun AppRow(app: App, e: Links.Entry, onClick: () -> Unit) = Surface(onClick, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.heightIn(min = 76.dp).padding(start = Gutter, end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(e.id, Modifier.size(52.dp))
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(e.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (e.stage) {
                Links.Stage.Original -> {}
                Links.Stage.Making -> Meter(e.progress, Modifier.padding(top = 8.dp))
                Links.Stage.Made, Links.Stage.Swapping -> Text("One step left", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                Links.Stage.Ready -> Text("Voice-ready", style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
        }
        Icn(if (e.stage == Links.Stage.Ready) R.drawable.ic_check else if (e.stage == Links.Stage.Original) R.drawable.ic_plus else R.drawable.ic_chevron_right)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AppSheet(app: App, e: Links.Entry, voice: Voice, close: () -> Unit, go: (Intent) -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.background, dragHandle = null) {
    AppPage(app, e, voice, Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp), go)
}

/** What it takes to get the voice into one app, said before anything happens. */
@Composable fun AppPage(app: App, e: Links.Entry, voice: Voice, modifier: Modifier = Modifier, go: (Intent) -> Unit) = Column(modifier.fillMaxWidth()) {
    val pm = LocalContext.current.packageManager; val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${e.id}"))
    Row(Modifier.padding(start = Gutter, end = Gutter, top = 26.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(e.id, Modifier.size(64.dp)); Face(lookOf(voice), Modifier.offset(x = (-12).dp).size(64.dp).clip(CircleShape))
        Text(when (e.stage) { Links.Stage.Ready -> "${e.name} is voice-ready"; Links.Stage.Making -> "Making the copy"; Links.Stage.Original -> "Be ${voice.name} in ${e.name}"; else -> "The copy is ready" }, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
    }
    e.note?.let { Problem(it, Modifier.padding(bottom = 16.dp)) }
    when (e.stage) {
        Links.Stage.Original -> {
            Words("Android won't let one app touch another app's microphone. So Undertone makes a copy of ${e.name} that takes its sound from Undertone, and you use that copy from then on.")
            Before("You start fresh", "Android removes the normal ${e.name} first, so you sign in again. Anything kept only on this phone is deleted. Back up your chats before you go on.")
            Before("It may break the rules", "Many apps, Discord included, don't allow changed versions and can close accounts that use one. Try it with an account you can afford to lose.")
            Before("Some things can stop working", "Mostly notifications, signing in with Google and automatic updates. Banking apps and some games won't open at all.")
            Keys(Modifier.padding(top = 24.dp)) { Key("Make the copy", { app.links.make(e.id) }, Modifier.weight(1f), tone = Tone.Ink, big = true) }
            Text("Nothing is removed yet. You decide that in the next step.", Modifier.padding(horizontal = Gutter, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Links.Stage.Making -> { Meter(e.progress, Modifier.padding(horizontal = Gutter, vertical = 8.dp)); Words("Usually under a minute. ${e.name} isn't touched while this runs.", Modifier.padding(top = 10.dp)); Keys(Modifier.padding(top = 22.dp)) { Key("Cancel", { app.links.cancel(e.id) }, Modifier.weight(1f)) } }
        Links.Stage.Made, Links.Stage.Swapping -> {
            val allowed = app.links.mayInstall
            Words(if (allowed) "Android asks twice: once to remove the normal ${e.name}, once to install the copy. Your data in ${e.name} on this phone is deleted when you agree to the first. Google may warn you about the copy, because it didn't come from its store." else "Android first needs your permission for Undertone to install apps. Switch it on, then come back here.")
            Keys(Modifier.padding(top = 24.dp)) { if (allowed) Key("Swap it in", { app.links.swap(e.id) }, Modifier.weight(1.6f), tone = Tone.Ink) else Key("Open the setting", { go(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName))) }, Modifier.weight(1.6f), tone = Tone.Ink); Key("Delete copy", { app.links.cancel(e.id) }, Modifier.weight(1.1f)) }
        }
        Links.Stage.Ready -> {
            Words("Open it and talk. The voice comes on by itself whenever ${e.name} uses the microphone, and you can switch voices from the notification.")
            Before("When it needs an update", "Remove this copy, install ${e.name} again from the app store, then make it voice-ready again.")
            Keys(Modifier.padding(top = 24.dp)) { Key("Open ${e.name}", { pm.getLaunchIntentForPackage(e.id)?.let(go) }, Modifier.weight(1f), tone = Tone.Ink, big = true) }
            Keys(Modifier.padding(top = 8.dp)) { Key("Remove the copy", { app.links.remove(e.id) }, Modifier.weight(1.3f)); Key("App store", { go(store) }, Modifier.weight(1f)) }
        }
    }
}
@Composable private fun Before(title: String, text: String) = Column(Modifier.padding(start = Gutter, end = Gutter, top = 18.dp)) { Text(title, style = MaterialTheme.typography.titleLarge); Text(text, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable private fun WebDialog(close: () -> Unit, go: (CallSite) -> Unit) {
    var address by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
    fun open() { CallSite.parse(address)?.let(go) ?: run { bad = true } }
    AlertDialog(close, containerColor = MaterialTheme.colorScheme.background, title = { Text("Another website", style = MaterialTheme.typography.headlineSmall) },
        text = { OutlinedTextField(address, { address = it; bad = false }, singleLine = true, isError = bad, label = { Text("Web address") }, supportingText = if (bad) ({ Text("Enter a full address, like call.example.com") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { open() })) },
        confirmButton = { TextButton(::open) { Text("Open", style = MaterialTheme.typography.labelLarge) } }, dismissButton = { TextButton(close) { Text("Cancel", style = MaterialTheme.typography.labelLarge) } })
}
