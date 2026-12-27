package app.undertone.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.undertone.App
import app.undertone.calls.CallScreen
import app.undertone.calls.CallSite
import app.undertone.live.Live

enum class Tab { Live, Convert, Voices, Calls }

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
    val live by app.live.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val site = nav.call
        when {
            site != null -> CallScreen(app, site) { nav.call = null }
            nav.cloning -> { BackHandler { app.clone.reset(); nav.cloning = false }; CloneScreen(app) { nav.cloning = false } }
            nav.about -> { BackHandler { nav.about = false }; AboutScreen { nav.about = false } }
            nav.tuning -> { BackHandler { nav.tuning = false }; TuneScreen(app, { nav.about = true }) { nav.tuning = false } }
            else -> {
                BackHandler(nav.tab != Tab.Live) { nav.tab = Tab.Live }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).then(if (nav.tab == Tab.Live) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBars))) {
                        when (nav.tab) {
                            Tab.Live -> LiveScreen(app, live, nav)
                            Tab.Voices -> VoicesScreen(app, live, nav)
                            Tab.Calls -> CallsScreen(app, nav)
                            Tab.Convert -> ConvertScreen(app, live)
                        }
                    }
                    Tabs(nav, live.phase == Live.Phase.On)
                }
            }
        }
    }
}

/** Four words along the bottom edge. A bar marks where you are; a red square on Live means the microphone is on. */
@Composable private fun Tabs(nav: Nav, onAir: Boolean) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.background(c.background)) {
        Rule()
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).selectableGroup()) {
            for (t in Tab.entries) {
                val here = nav.tab == t
                Box(Modifier.weight(1f).height(60.dp).selectable(here, role = Role.Tab) { nav.tab = t }.drawBehind { if (here) drawRect(c.onSurface, size = Size(size.width, 4.dp.toPx())) }, Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (t == Tab.Live && onAir) Box(Modifier.padding(end = 7.dp).size(9.dp).background(c.error).semantics { contentDescription = "Microphone is on" })
                        Text(t.name, style = MaterialTheme.typography.titleLarge, color = if (here) c.onSurface else c.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}
