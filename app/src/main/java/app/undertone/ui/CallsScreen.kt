package app.undertone.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.undertone.App
import app.undertone.calls.CallSite

@Composable fun CallsScreen(app: App, nav: Nav) {
    val withMic = rememberMic(app); val c = MaterialTheme.colorScheme
    var address by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
    fun open(s: CallSite) = withMic { app.studio.stopPlaying(); nav.call = s }
    fun go() { CallSite.parse(address)?.let(::open) ?: run { bad = true } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding()) {
        Head("Calls"); Words("Open the call here and people hear your new voice."); Rule(Modifier.padding(top = 18.dp))
        Link("Test call", "Hear yourself the way others will. Wear headphones.") { open(CallSite.Test) }; Rule()
        Link("Discord", "Sign in on Discord's website, then join a voice channel.") { open(CallSite.Discord) }; Rule()
        Link("Jitsi Meet", "Free group calls with a link.") { open(CallSite.Jitsi) }; Rule()
        Sub("Another calling website")
        Row(Modifier.padding(horizontal = Gutter), Arrangement.spacedBy(4.dp), Alignment.Top) {
            OutlinedTextField(address, { address = it; bad = false }, Modifier.weight(1f), singleLine = true, isError = bad, label = { Text("Web address") },
                supportingText = if (bad) ({ Text("Enter a full address, like call.example.com") }) else null, colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = c.surfaceContainerLowest, unfocusedContainerColor = c.surfaceContainerLowest, errorContainerColor = c.surfaceContainerLowest),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }))
            Key("Open", ::go, Modifier.padding(top = 8.dp).height(56.dp), tone = Tone.Ink)
        }
        Sub("What can't change"); Words("The separate Discord app and ordinary phone calls still hear your real voice, because Android keeps each app's microphone to itself. For those, make a voice note in Convert and share it.")
        Spacer(Modifier.height(28.dp))
    }
}
