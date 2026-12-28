package app.undertone.calls

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.*
import app.undertone.App
import app.undertone.R
import app.undertone.media.toPcm16
import app.undertone.live.Live
import app.undertone.ui.*
import kotlinx.coroutines.launch

/** Hosts a call page and feeds it the live voice through assets/calls/mic.js. */
@SuppressLint("SetJavaScriptEnabled")
class CallView(private val app: App, val site: CallSite, web: WebView, private val onCrash: () -> Unit = {}) {
    @Volatile private var page: JavaScriptReplyProxy? = null; private var crashed = false
    val web = web.apply {
        settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true; loadWithOverviewMode = site != CallSite.Test; builtInZoomControls = true; displayZoomControls = false
            allowFileAccess = false; allowContentAccess = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Phone browsers are sent to the app store by Discord; its web client only opens for desktop browsers.
            if (site != CallSite.Test) userAgentString = userAgentString.replace(Regex("\\(Linux;[^)]*\\)"), "(X11; Linux x86_64)").replace(Regex(" Version/[0-9.]+"), "").replace(" Mobile", "")
        }
        val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).addPathHandler("/res/", WebViewAssetLoader.ResourcesPathHandler(context)).build()
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = if (site == CallSite.Test) assets.shouldInterceptRequest(r.url) else null
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme == "https" && (!r.isForMainFrame || sameSite(r.url.host.orEmpty()))) return false
                if (r.hasGesture() && r.url.scheme in listOf("https", "http")) runCatching { v.context.startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }
            /** The page runs in its own process. Unless this says it coped, Android ends the whole app along with it. */
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { crashed = true; app.live.callSink = null; page = null; onCrash(); return true }
        }
        webChromeClient = object : WebChromeClient() { override fun onPermissionRequest(r: PermissionRequest) = r.deny() }
    }
    val supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    private val binary = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
    private fun sameSite(h: String): Boolean { val base = Uri.parse(site.url).host.orEmpty().removePrefix("www."); return h == base || h.endsWith(".$base") }

    fun open() {
        if (!supported) return
        val only = setOf(site.origin)
        WebViewCompat.addWebMessageListener(web, "UndertoneMic", only) { _, _, _, main, reply -> if (main) page = reply }
        WebViewCompat.addDocumentStartJavaScript(web, app.assets.open("calls/mic.js").bufferedReader().readText(), only)
        app.live.callSink = { x -> if (page != null && x.isNotEmpty()) { val b = toPcm16(x); web.post { send(b) } } }
        web.loadUrl(site.url)
    }
    private fun send(b: ByteArray) { runCatching { page?.let { if (binary) it.postMessage(b) else it.postMessage(android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)) } } }
    fun close() { app.live.callSink = null; page = null; if (!crashed) { web.stopLoading(); web.loadUrl("about:blank") }; web.destroy() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun CallScreen(app: App, site: CallSite, close: () -> Unit) {
    val context = LocalContext.current; val c = MaterialTheme.colorScheme
    val live by app.live.state.collectAsStateWithLifecycle(); val voice = app.voices[live.voiceId]
    var attempt by remember { mutableIntStateOf(0) }; var stopped by remember(attempt) { mutableStateOf(false) }
    val call = remember(attempt) { runCatching { CallView(app, site, WebView(context)) { stopped = true }.also { it.open() } }.getOrNull() }
    var sheet by remember { mutableStateOf(false) }; var leaving by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    val startedHere = remember { live.phase == Live.Phase.Off }
    LaunchedEffect(Unit) { app.live.start() }
    DisposableEffect(call) { onDispose { call?.close() } }
    DisposableEffect(Unit) { onDispose { if (startedHere) app.live.stop() } }
    BackHandler { if (!stopped && call?.web?.canGoBack() == true && site != CallSite.Test) call.web.goBack() else leaving = true }
    Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding()) {
        if (call == null || !call.supported) Box(Modifier.weight(1f), Alignment.Center) { Problem("Update Android System WebView in the Play Store, then try again. The version on this phone can't use your new voice in calls.") }
        else if (stopped) CallStopped(site, Modifier.weight(1f)) { attempt++ }
        else key(call) { AndroidView({ call.web }, Modifier.weight(1f).fillMaxWidth()) }
        live.note?.let { Problem(it, Modifier.padding(vertical = 10.dp)) }
        val off = live.phase == Live.Phase.Off
        Row(Modifier.background(c.background).padding(start = 12.dp, end = Gutter, top = 10.dp, bottom = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            val pose by rememberLivePose(app.live.scope, live.phase == Live.Phase.On, live.muted, voice.id)
            Surface({ sheet = true }, Modifier.size(60.dp), shape = androidx.compose.foundation.shape.CircleShape) { Face(lookOf(voice), Modifier.fillMaxSize().semantics { contentDescription = "Speaking as ${voice.name}. Change voice" }, { pose }) }
            if (off) Key("Turn on", app.live::start, Modifier.weight(1.2f)) else Key(if (live.muted) "Muted" else if (live.phase == Live.Phase.Starting) "Starting" else "Mute", { app.live.mute(!live.muted) }, Modifier.weight(1.2f), on = live.muted)
            Key("Leave", { leaving = true }, Modifier.weight(1f), tone = if (off) Tone.Plain else Tone.Ink)
        }
    }
    if (sheet) {
        val voices by app.voices.voices.collectAsStateWithLifecycle(); val clips by app.clips.clips.collectAsStateWithLifecycle()
        VoiceSheet(app, voices, live.voiceId, { sheet = false }, extra = { if (clips.isNotEmpty()) Column { Sub("Play a clip into the call"); for (k in clips.take(3)) { Link("${k.title}, ${clock(k.seconds)}", null) { scope.launch { app.studio.pcm(k)?.let(app.live::inject) }; sheet = false } } } }) { app.live.choose(it) }
    }
    if (leaving) AlertDialog({ leaving = false }, containerColor = c.background, confirmButton = { TextButton({ leaving = false; close() }) { Text("Leave", color = c.onErrorContainer) } }, dismissButton = { TextButton({ leaving = false }) { Text("Stay") } },
        title = { Text("Leave ${site.name}?", style = MaterialTheme.typography.headlineSmall) }, text = { Text("This ends any call in progress.") })
}

@Composable fun CallStopped(site: CallSite, modifier: Modifier = Modifier, again: () -> Unit) = Column(modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
    Problem("${site.name} stopped working, so you've dropped out. Your voice is still ready.")
    Keys { Key("Open it again", again, Modifier.weight(1f), tone = Tone.Ink) }
}
