package app.undertone

import androidx.test.core.app.ApplicationProvider
import app.undertone.clone.*
import app.undertone.data.Settings
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** Whatever goes wrong while a voice is being learned, the clip and the work so far have to be there afterwards. */
@RunWith(RobolectricTestRunner::class)
class ProgressTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val dir = File(app.filesDir, "clone"); private val clip = File(dir, "clip.pcm")
    @After fun tidy() { dir.deleteRecursively(); File(app.filesDir, "encoder").deleteRecursively() }

    /** What the app has on disk right after [seconds] of a recording. */
    private fun recorded(seconds: Int, more: JSONObject.() -> Unit = {}) {
        dir.mkdirs(); File(dir, "draft.json").writeText(JSONObject().put("id", "v1").put("name", "").put("uri", "").put("read", true).apply(more).toString())
        // Something with the ups and downs of speech: a buzz that comes and goes in syllables over a quiet room.
        val r = java.util.Random(3); val b = ByteArray(seconds * 32000); for (i in 0 until seconds * 16000) { val on = maxOf(0.0, sin(2 * PI * 2.2 * i / 16000)); var v = r.nextGaussian() * 12; for (h in 1..12) v += on * 2600 / h * sin(2 * PI * 130 * h * i / 16000); val s = v.toInt().coerceIn(-32768, 32767); b[2 * i] = s.toByte(); b[2 * i + 1] = (s shr 8).toByte() }
        clip.writeBytes(b)
    }
    private fun job(link: String = "http://nowhere.invalid/f", online: () -> Boolean = { true }) = CloneJob(app, ModelFile(File(app.filesDir, "enc"), link, 1000, 1000, listOf("0")) {}, ModelFile(File(app.filesDir, "enc"), link, 1000, 1000, listOf("0"), "separator/v.onnx") {}, online)
    private fun CloneJob.until(what: (CloneJob.Step) -> Boolean): CloneJob.Step { val end = System.currentTimeMillis() + 20_000; while (!what(step.value)) { assertTrue("stuck at ${step.value}", System.currentTimeMillis() < end); Thread.sleep(10); ShadowLooper.idleMainLooper() }; return step.value }

    @Test fun aRecordingIsStillThereAfterTheAppWasClosed() { recorded(40); val s = job().step.value; assertEquals(CloneJob.Step.Paused("", 40, false), s) }
    @Test fun nothingStartsByItselfAndNothingIsThereAtFirst() = assertEquals(CloneJob.Step.Idle, job().step.value)

    @Test fun aFailedDownloadKeepsTheClip() {
        recorded(40); val before = clip.readBytes(); val j = job(); j.carryOn(); val f = j.until { it is CloneJob.Step.Failed } as CloneJob.Step.Failed; println("PROGRESS ${f.why}")
        assertTrue(f.again); assertTrue(f.blocked); assertArrayEquals(before, clip.readBytes()); assertTrue(job().step.value is CloneJob.Step.Paused)
        j.carryOn(); j.until { it is CloneJob.Step.Working }; j.until { it is CloneJob.Step.Failed }; assertArrayEquals(before, clip.readBytes()) // trying again and again costs nothing either
    }
    @Test fun offlineItWaitsAndPausingKeepsEverything() {
        recorded(40); val j = job { false }; j.carryOn(); val w = j.until { it is CloneJob.Step.Working && it.download?.trouble != null } as CloneJob.Step.Working; assertTrue(w.download!!.trouble!!.startsWith("Waiting")); j.pause()
        assertTrue(j.step.value is CloneJob.Step.Paused); Thread.sleep(300); ShadowLooper.idleMainLooper(); assertTrue("${j.step.value}", j.step.value is CloneJob.Step.Paused); assertEquals(40 * 32000L, clip.length())
    }
    @Test fun carryingOnNeverLooksLikeStartingOver() {
        recorded(40); File(app.filesDir, "enc/encoder").mkdirs(); File(app.filesDir, "enc/encoder/speaker.int8.onnx.part").writeBytes(ByteArray(600)); val j = job { false }; val before = j.overall(j.step.value); assertTrue("$before", before > .45f)
        j.carryOn(); var least = 1f; j.until { least = minOf(least, j.overall(it)); it is CloneJob.Step.Working && it.download?.trouble != null }; j.pause(); File(app.filesDir, "enc").deleteRecursively(); assertTrue("fell from $before to $least", least >= before - .001f)
    }
    @Test fun aClipThatCantWorkSaysSoBeforeTheBigDownload() { recorded(40); clip.writeBytes(ByteArray(40 * 32000)); val j = job { throw AssertionError("asked for the network") }; j.carryOn(); val f = j.until { it is CloneJob.Step.Failed } as CloneJob.Step.Failed; println("PROGRESS ${f.why}"); assertFalse(f.again) }
    @Test fun aLearnedVoiceOnlyNeedsAName() {
        recorded(40) { put("learned", JSONObject("""{"emb":[${List(256) { ".5" }.joinToString(",")}],"used":31,"total":40,"snr":28.5,"same":0.8,"others":false}""")) }
        assertEquals(CloneJob.Step.Paused("", 40, true), job().step.value)
    }
    @Test fun deletingLeavesNothingBehind() { recorded(40); val j = job(); j.discard(); assertEquals(CloneJob.Step.Idle, j.step.value); val end = System.currentTimeMillis() + 5000; while (dir.exists() && System.currentTimeMillis() < end) { Thread.sleep(10); ShadowLooper.idleMainLooper() }; assertFalse(dir.exists()); assertEquals(CloneJob.Step.Idle, job().step.value) }

    @Test fun resetGoesToWhatSuitsThePhoneAndCanBeUndone() {
        val s = app.settings; s.loads = listOf(.4f, .8f, 1.3f); s.bestThreads = 3; val mine = Settings.Tuning(.9f, .2f, -2f, false, 4, 3, 200); s.tuning = mine
        s.tuning = s.fresh; assertEquals(Settings.Tuning(.6f, .6f, 0f, true, 3, 1, 0), s.tuning); s.tuning = mine; assertEquals(mine, s.tuning)
        s.loads = listOf(.2f, .3f, .4f); assertEquals(2, s.bestSteps); s.loads = emptyList(); assertEquals(2, s.bestSteps)
    }
}
