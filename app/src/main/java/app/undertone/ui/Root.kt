package app.undertone.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.R
import app.undertone.calls.CallScreen
import app.undertone.calls.CallSite
import app.undertone.live.Live

enum class Tab(val icon: Int) { Live(0), Convert(R.drawable.ic_swap), Voices(R.drawable.ic_voices), Apps(R.drawable.ic_apps) }

/** Where the app is. Held by the activity, so a shared clip can open the right tab. */
class Nav {
    var tab by mutableStateOf(Tab.Live)
    var cloning by mutableStateOf(false)
    var tuning by mutableStateOf(false)
    var about by mutableStateOf(false)
    var call by mutableStateOf<CallSite?>(null)
}

/** Runs [then] once the microphone may be used, asking first if needed. */
@Composable fun rememberMic(app: App): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.RECORD_AUDIO] == true) next?.invoke() else app.live.failed("Undertone needs the microphone to change your voice. Allow it in Android's app settings.")
        next = null
    }
    return { then ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) then()
        else { next = then; ask.launch(listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 }).toTypedArray()) }
    }
}

@Composable fun Root(app: App, nav: Nav) = UndertoneTheme {
    val live by app.live.state.collectAsStateWithLifecycle(); val voices by app.voices.voices.collectAsStateWithLifecycle()
    val voice = voices.firstOrNull { it.id == live.voiceId } ?: app.voices[null]; val look = lookOf(voice)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val site = nav.call
        when {
            site != null -> CallScreen(app, site) { nav.call = null }
            nav.cloning -> { BackHandler { app.clone.stopRecording(); nav.cloning = false }; CloneScreen(app) { nav.cloning = false } }
            nav.about -> { BackHandler { nav.about = false }; AboutScreen { nav.about = false } }
            nav.tuning -> { BackHandler { nav.tuning = false }; TuneScreen(app, { nav.about = true }) { nav.tuning = false } }
            else -> {
                BackHandler(nav.tab != Tab.Live) { nav.tab = Tab.Live }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).then(if (nav.tab == Tab.Live) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBars))) {
                        when (nav.tab) {
                            Tab.Live -> LiveScreen(app, live, nav)
                            Tab.Voices -> VoicesScreen(app, live, nav)
                            Tab.Apps -> AppsScreen(app, live, voice, nav)
                            Tab.Convert -> ConvertScreen(app, live)
                        }
                    }
                    if (nav.tab == Tab.Live) { val skin by animateColorAsState(look.skin, tween(260), label = "skin"); VoiceTheme(skin) { Tabs(nav, look, live.phase == Live.Phase.On) } } else Tabs(nav, look, live.phase == Live.Phase.On)
                }
            }
        }
    }
}

/** The face in the first tab is the voice you're using, so it's always clear who you are, and awake while you're live. */
@Composable private fun Tabs(nav: Nav, look: Look, onAir: Boolean) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.background).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 8.dp).selectableGroup()) {
        for (t in Tab.entries) {
            val here = nav.tab == t; val tint = if (here) c.onSurface else c.onSurfaceVariant
            Column(Modifier.weight(1f).heightIn(min = 68.dp).clip(MaterialTheme.shapes.large).selectable(here, role = Role.Tab) { nav.tab = t }.padding(vertical = 8.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                if (t == Tab.Live) Face(look, Modifier.size(28.dp).clip(CircleShape).then(if (here) Modifier.border(2.dp, c.onSurface, CircleShape) else Modifier).semantics { if (onAir) contentDescription = "Microphone is on" }, { if (onAir) Pose(.5f) else Asleep })
                else Icn(t.icon, tint = tint, size = 28.dp)
                Text(t.name, Modifier.padding(top = 4.dp), autoSize = TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelMedium.fontSize), softWrap = false, style = MaterialTheme.typography.labelMedium, fontWeight = if (here) FontWeight.ExtraBold else FontWeight.Medium, color = tint, maxLines = 1)
            }
        }
    }
}
