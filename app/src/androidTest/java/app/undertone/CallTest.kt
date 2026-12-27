package app.undertone

import android.content.Intent
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.undertone.calls.CallSite
import app.undertone.calls.CallView
import app.undertone.engine.CHUNK
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Speech handed to a call page has to come out at the far end of a real WebRTC connection in Android's WebView. */
@RunWith(AndroidJUnit4::class)
class CallTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as App
    private fun js(w: WebView, code: String): String { var r = ""; val l = CountDownLatch(1); inst.runOnMainSync { w.evaluateJavascript(code) { r = it; l.countDown() } }; l.await(20, TimeUnit.SECONDS); return r }

    @Test fun speechReachesTheOtherEnd() {
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var call: CallView
        inst.runOnMainSync { call = CallView(app, CallSite.Test, WebView(activity)); activity.addContentView(call.web, ViewGroup.LayoutParams(-1, -1)); call.open() }
        assertTrue(call.supported)
        val x = app.engine.sample(); var at = 0; var state = ""
        val end = System.currentTimeMillis() + 60_000; var next = System.currentTimeMillis(); var checked = 0L
        while (System.currentTimeMillis() < end) {
            if (at + CHUNK > x.size) at = 0
            app.live.callSink?.invoke(x.copyOfRange(at, at + CHUNK)); at += CHUNK
            next += 160; Thread.sleep((next - System.currentTimeMillis()).coerceAtLeast(0))
            if (System.currentTimeMillis() - checked > 4000) {
                checked = System.currentTimeMillis()
                state = js(call.web, "JSON.stringify([document.getElementById('h').textContent, document.getElementById('o').textContent, window.peak||0, window.rtp?window.rtp.packetsReceived:0, navigator.userAgent.match(/Chrome.[0-9]+/)[0]])"); println("CALL $state")
                val peak = Regex("lost[^,]*,([0-9]+),([0-9]+)").find(state)
                if (peak != null && peak.groupValues[1].toInt() > 25 && peak.groupValues[2].toInt() > 100) break
            }
        }
        inst.runOnMainSync { call.close(); activity.finish() }
        assertTrue("nothing heard: $state", Regex("lost[^,]*,([0-9]+)").find(state)?.groupValues?.get(1)?.toInt()?.let { it > 25 } == true)
    }

    /** A page that dies must not take the app, and the live voice, down with it. */
    @Test fun survivesACrashedPage() {
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val gone = CountDownLatch(1); lateinit var call: CallView
        inst.runOnMainSync { call = CallView(app, CallSite.Test, WebView(activity)) { gone.countDown() }; activity.addContentView(call.web, ViewGroup.LayoutParams(-1, -1)); call.open() }
        Thread.sleep(3000); inst.runOnMainSync { call.web.loadUrl("chrome://crash") }
        assertTrue("the crash was never reported", gone.await(60, TimeUnit.SECONDS)); inst.runOnMainSync { call.close(); activity.finish() }
    }
}
