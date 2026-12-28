package app.undertone

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.undertone.link.Links
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import kotlin.math.PI
import kotlin.math.sin

/**
 * The whole way on a real Android: make the test calling app voice-ready, swap it in through Android's own installer,
 * let it place a WebRTC call, and check that its "microphone" carries what Undertone put there.
 * Install it first: adb install testcall-debug.apk
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LinkOnPhoneTest {
    private val i = InstrumentationRegistry.getInstrumentation(); private val app = i.targetContext.applicationContext as App; private val ui = UiDevice.getInstance(i)
    private val id = "app.undertone.testcall"
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(i.uiAutomation.executeShellCommand(c)).use { String(it.readBytes()) }
    private fun stage() = app.links.apps.value?.find { it.id == id }
    private fun until(what: String, seconds: Int, ok: () -> Boolean) { val end = System.currentTimeMillis() + seconds * 1000L; while (!ok()) { if (System.currentTimeMillis() > end) fail("$what: ${stage()}"); Thread.sleep(500) } }

    /** Undertone's part is replaced by a 440 Hz tone, which can't be mistaken for anything the emulator's microphone gives. */
    @Before fun tone() { var n = 0; assumeTrue("$id is not installed", runCatching { app.packageManager.getPackageInfo(id, 0) }.isSuccess)
        app.live.standIn = { x -> FloatArray(x.size) { (.3 * sin(2 * PI * 440 * n++ / 16000)).toFloat() } }; app.live.inApps(true) }
    /** The app goes first, or its last sounds would wake the real voices and hold up the next test. */
    @After fun back() { sh("am force-stop $id"); app.live.inApps(true); app.live.standIn = null }

    @Test fun a_swapsTheAppIn() {
        sh("appops set ${app.packageName} REQUEST_INSTALL_PACKAGES allow")
        i.runOnMainSync { app.links.refresh() }; until("list", 60) { stage() != null }
        if (stage()!!.stage == Links.Stage.Ready) return
        val t0 = System.currentTimeMillis(); i.runOnMainSync { app.links.make(id) }
        until("make", 600) { stage()!!.stage != Links.Stage.Making }; println("LINK made on the phone in ${System.currentTimeMillis() - t0} ms")
        assertEquals(stage().toString(), Links.Stage.Made, stage()!!.stage)
        i.targetContext.startActivity(i.targetContext.packageManager.getLaunchIntentForPackage(app.packageName)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); Thread.sleep(4000)
        i.runOnMainSync { app.links.swap(id) }
        for (step in 1..2) { val b = ui.wait(Until.findObject(By.res("android", "button1")), 120_000) ?: ui.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)ok|install"))), 60_000); assertNotNull("dialog $step", b); println("LINK dialog $step: ${b.text}"); b.click(); Thread.sleep(3000) }
        until("install", 300) { stage()!!.stage == Links.Stage.Ready }
        sh("pm grant $id android.permission.RECORD_AUDIO")
    }

    /** What the app hears, second by second, until [enough]. The first seconds can have gaps while the buffer finds out how slow this phone is. */
    private fun heard(how: String, enough: (List<Pair<Double, Double>>) -> Boolean = { it.hasTone() >= 3 }): List<Pair<Double, Double>> {
        sh("logcat -c"); sh("am force-stop $id"); sh("pm grant $id android.permission.RECORD_AUDIO"); sh("am start -W -n $id/.Main --es how $how")
        val line = Regex("$how heard rms=([\\d.]+) hz=(\\d+)"); val end = System.currentTimeMillis() + 240_000; var l = emptyList<Pair<Double, Double>>()
        while (System.currentTimeMillis() < end) { l = line.findAll(sh("logcat -d -s TestCall")).map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }.toList(); if (enough(l)) break; Thread.sleep(1000) }
        println("LINK $how ${sh("logcat -d -s TestCall").lines().filter { "low latency" in it || "side" in it }.map { it.substringAfter("TestCall: ") }} $l"); return l
    }
    private fun List<Pair<Double, Double>>.hasTone() = count { it.first in .15.. .25 && it.second in 430.0..450.0 }

    @Test fun b_webrtcCallCarriesTheVoice() {
        val l = heard("webrtc"); assertTrue(l.toString(), l.hasTone() >= 3); assertEquals("Test call", app.live.state.value.guest?.name)
        app.live.inApps(false); val own = heard("webrtc") { it.size >= 4 }; assertEquals("own voice when switched off $own", 0, own.hasTone()); assertTrue(own.isNotEmpty())
    }
    @Test fun c_everyWayOfReadingWorks() { val bad = listOf("short", "float", "byte", "buffer").filter { heard(it).hasTone() < 3 }; assertEquals(emptyList<String>(), bad) }
}
