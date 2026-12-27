package app.undertone.live

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.undertone.App
import app.undertone.MainActivity
import app.undertone.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Keeps the voice running while another app is on screen, with mute, voice and stop controls in the notification. */
class LiveService : Service() {
    private val app get() = application as App
    private val scope = MainScope()
    override fun onBind(i: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "stop" -> { app.live.stop(); return START_NOT_STICKY }
            "mute" -> { app.live.mute(!app.live.state.value.muted); return START_NOT_STICKY }
            "next" -> { app.live.next(); return START_NOT_STICKY }
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("live", "Live voice", NotificationManager.IMPORTANCE_LOW))
        try {
            ServiceCompat.startForeground(this, 1, notification(), if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        } catch (e: Exception) { app.live.failed("Android blocked the microphone. Open Undertone and try again."); stopSelf(); return START_NOT_STICKY }
        app.live.begin()
        scope.launch { app.live.state.map { it.voiceId to it.muted }.distinctUntilChanged().collect { getSystemService(NotificationManager::class.java).notify(1, notification()) } }
        return START_NOT_STICKY
    }
    private fun action(a: String, title: String) = NotificationCompat.Action(0, title, PendingIntent.getService(this, a.hashCode(), Intent(this, LiveService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE))
    private fun notification(): Notification {
        val s = app.live.state.value
        return NotificationCompat.Builder(this, "live").setSmallIcon(R.drawable.ic_voices).setContentTitle("Live as ${app.voices[s.voiceId].name}").setContentText(if (s.muted) "Muted" else "Your microphone is on")
            .setOngoing(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action("mute", if (s.muted) "Unmute" else "Mute")).addAction(action("next", "Next voice")).addAction(action("stop", "Stop")).build()
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
