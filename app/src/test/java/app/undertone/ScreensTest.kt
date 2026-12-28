package app.undertone

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import app.undertone.calls.CallSite
import app.undertone.calls.CallStopped
import app.undertone.clone.*
import app.undertone.data.*
import app.undertone.engine.*
import app.undertone.link.Links
import app.undertone.live.*
import app.undertone.media.readWav
import app.undertone.ui.*
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Draws every screen with real voice data. Pictures go to the folder named by UNDERTONE_SCREENS. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val out = System.getenv("UNDERTONE_SCREENS")
    private val sample by lazy { app.engine.sample() }

    private fun ready() {
        assumeTrue(out != null)
        var n = 0; while (app.voices.voices.value.any { app.previews[it.id] == null } && n++ < 200) { Thread.sleep(20); ShadowLooper.idleMainLooper() }
    }
    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false // the live chart never comes to rest
        rule.setContent { UndertoneTheme { androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { content() } } }
        repeat(40) { rule.mainClock.advanceTimeByFrame() }; rule.onRoot().captureRoboImage(File(out, "$name.png").path)
    }
    private fun audio(name: String) = readWav(app.assets.open("previews/$name.wav"))
    private fun liveScope() { val s = app.live.scope; s.clear(); val y = audio("Juno"); val late = 4800
        for (at in 0 until 71_680 step CHUNK) s.push(FloatArray(CHUNK) { sample.getOrElse(at + it) { 0f } }, FloatArray(CHUNK) { y.getOrElse(at + it - late) { 0f } }) }
    private fun source(done: Float?) = Studio.Source("birthday-speech", 42, null, "video/avc", null, Sonagram.overview(sample.size, Studio.WIDTH) { p, n -> sample.copyOfRange(p, minOf(sample.size, p + n)) },
        ByteArray(Studio.WIDTH * Sonagram.ROWS).also { val y = audio("Juno"); Sonagram.overview(y.size, Studio.WIDTH) { p, n -> y.copyOfRange(p, minOf(y.size, p + n)) }.data.copyInto(it) }).let { Studio.State(source = it, converting = done) }
    private val juno get() = Live.State(voiceId = "preset:Juno")
    private fun night() = RuntimeEnvironment.setQualifiers("+night")

    @Test fun liveOff() { ready(); shot("live_off") { Root(app, Nav()) } }
    @Test fun liveOn() { ready(); liveScope(); app.live._state.value = juno.copy(phase = Live.Phase.On, delayMs = 310, load = .3f); shot("live_on") { Root(app, Nav()) } }
    @Test fun liveOnNight() { ready(); night(); liveScope(); app.live._state.value = juno.copy(phase = Live.Phase.On, delayMs = 310); shot("live_on_night") { Root(app, Nav()) } }
    @Test fun voices() { ready(); shot("voices") { Root(app, Nav().apply { tab = Tab.Voices }) } }
    @Test fun voicesNight() { ready(); night(); shot("voices_night") { Root(app, Nav().apply { tab = Tab.Voices }) } }
    @Test fun convertEmpty() { ready(); shot("convert_empty") { Root(app, Nav().apply { tab = Tab.Convert }) } }
    @Test fun convertReady() { ready(); app.studio._state.value = source(null); shot("convert_ready") { Root(app, Nav().apply { tab = Tab.Convert }) } }
    @Test fun convertWorking() { ready(); app.studio._state.value = source(.58f); shot("convert_working") { Root(app, Nav().apply { tab = Tab.Convert }) } }
    private fun apps() = listOf(Links.Entry("com.discord", "Discord", Links.Stage.Ready), Links.Entry("org.telegram.messenger", "Telegram", Links.Stage.Making, .6f), Links.Entry("com.whatsapp", "WhatsApp", Links.Stage.Original), Links.Entry("com.snapchat.android", "Snapchat", Links.Stage.Original))
    @Test fun apps_() { ready(); app.links.show(apps()); shot("apps") { Root(app, Nav().apply { tab = Tab.Apps }) } }
    @Test fun appsFirst() { ready(); app.links.show(apps().map { it.copy(stage = Links.Stage.Original) }); shot("apps_first") { Root(app, Nav().apply { tab = Tab.Apps }) } }
    @Test fun appPage() { ready(); shot("app_page") { AppPage(app, apps()[0].copy(stage = Links.Stage.Original), app.voices[null]) {} } }
    @Test fun appPageReady() { ready(); shot("app_page_ready") { AppPage(app, apps()[0], app.voices[null]) {} } }
    @Test fun liveInApp() { ready(); liveScope(); app.live._state.value = Live.State(phase = Live.Phase.On, voiceId = "preset:Atlas", delayMs = 310, guest = Guest("com.discord", "Discord")); shot("live_in_app") { Root(app, Nav()) } }
    /** Faces nobody drew by hand: the ones clones and blends get. */
    @Test fun facesMade() { ready(); val v = app.voices.voices.value; val made = List(15) { Voice("clone-$it", "V", "", Kind.Cloned, v[0].embedding) } + List(9) { n -> Voice("b$n", "B", "", Kind.Blended, v[0].embedding, listOf(v[n % 8].id, v[(n * 3 + 1) % 8].id), .3f + n * .05f) }
        shot("faces_made") { androidx.compose.foundation.layout.FlowRow { for (x in made) Face(lookOf(x), androidx.compose.ui.Modifier.size(130.dp, 100.dp), { Pose(if (x.kind == Kind.Cloned) .7f else 0f) }) } } }
    @Test fun faces() { ready(); shot("faces") { androidx.compose.foundation.layout.FlowRow { for (v in app.voices.voices.value) for (p in listOf(Pose(), Pose(.8f, .7f, 1f, .8f), Asleep)) Face(lookOf(v), androidx.compose.ui.Modifier.size(130.dp, 88.dp), { p }) } } }
    @Test fun callStopped() { ready(); shot("call_stopped") { CallStopped(CallSite.Test) {} } }
    @Test fun tune() { ready(); shot("tune") { Root(app, Nav().apply { tuning = true }) } }
    @Test fun clone() { ready(); shot("clone") { Root(app, Nav().apply { cloning = true }) } }
    @Test fun cloneDone() { ready(); val y = audio("Atlas"); app.clone._step.value = CloneJob.Step.Done(Learned(FloatArray(EMBEDDING) { 1f }, 72, 1260, 31f, .82f, true), "My voice", Preview(y, Sonagram.of(y)), .71f, false); shot("clone_done") { Root(app, Nav().apply { cloning = true }) } }
    @Test fun cloneDoneSong() { ready(); val y = audio("Wren"); app.clone._step.value = CloneJob.Step.Done(Learned(FloatArray(EMBEDDING) { 1f }, 72, 190, 8f, .8f, false), "My song", Preview(y, Sonagram.of(y)), .39f, true); shot("clone_done_song") { Root(app, Nav().apply { cloning = true }) } }
    private fun cloning(name: String, step: CloneJob.Step) { app.clone._step.value = step; shot(name) { Root(app, Nav().apply { cloning = true }) } }
    @Test fun cloneRecording() { ready(); cloning("clone_recording", CloneJob.Step.Recording(23, .5f)) }
    @Test fun cloneWorking() { ready(); cloning("clone_working", CloneJob.Step.Working(Stage.Fetching, .47f, ModelFile.Now(182_000_000, ModelFile.BYTES, 2_400_000f, null))) }
    @Test fun cloneWaiting() { ready(); cloning("clone_waiting", CloneJob.Step.Working(Stage.Fetching, .47f, ModelFile.Now(182_000_000, ModelFile.BYTES, 0f, "Waiting for the internet. It carries on by itself."))) }
    @Test fun clonePaused() { ready(); cloning("clone_paused", CloneJob.Step.Paused("My voice", 95, false)) }
    @Test fun cloneBlocked() { ready(); cloning("clone_blocked", CloneJob.Step.Failed("The phone is online, but this network won't open huggingface.co, where the file is kept. An ad blocker, VPN, private DNS or a school network can do that. Try mobile data or another Wi-Fi, or get the file with your browser.", true, true)) }
    @Test fun voicesLearning() { ready(); app.clone._step.value = CloneJob.Step.Working(Stage.Learning, .4f); shot("voices_learning") { Root(app, Nav().apply { tab = Tab.Voices }) } }
    @Test fun tuneTested() { ready(); RuntimeEnvironment.setQualifiers("w360dp-h1500dp"); app.settings.loads = listOf(.31f, .44f, .72f); app.settings.steps = 3; app.settings.melody = .8f; shot("tune_tested") { Root(app, Nav().apply { tuning = true }) } }
    @Test fun aboutPage() { ready(); shot("about") { Root(app, Nav().apply { about = true }) } }
    /** Largest text size on a small phone: nothing may be cut off that the user needs. */
    @Test fun bigText() { ready(); RuntimeEnvironment.setQualifiers("w320dp-h640dp"); RuntimeEnvironment.setFontScale(1.5f); shot("big_text") { Root(app, Nav()) } }
    @Test fun bigTextLive() { ready(); liveScope(); app.live._state.value = juno.copy(phase = Live.Phase.On, delayMs = 310, load = .3f); RuntimeEnvironment.setQualifiers("w320dp-h640dp"); RuntimeEnvironment.setFontScale(1.5f); shot("big_text_live") { Root(app, Nav()) } }
    @Test fun bigTextTune() { ready(); app.settings.loads = listOf(.31f, .44f, .72f); app.settings.melody = 1f; RuntimeEnvironment.setQualifiers("w320dp-h2400dp"); RuntimeEnvironment.setFontScale(1.5f); shot("big_text_tune") { Root(app, Nav().apply { tuning = true }) } }
}
