package app.undertone

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.undertone.clone.CloneJob
import app.undertone.clone.Stage
import app.undertone.link.Links
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Something the person started that takes a while. */
data class Work(val title: String, val text: String, val progress: Float)

/** What there is to do right now, for the notification. */
fun App.work(): Flow<Work?> = combine(clone.step, studio.state, links.apps) { c, s, a ->
    val making = a?.firstOrNull { it.stage == Links.Stage.Making }
    when {
        c is CloneJob.Step.Working -> Work("Learning a voice", c.download?.let { it.trouble ?: "Downloading, ${it.have / 1_000_000} of ${it.bytes / 1_000_000} MB" } ?: when (c.stage) { Stage.Reading -> "Reading your clip"; Stage.Separating -> "Taking out the music"; Stage.Choosing -> "Finding the clearest moments"; Stage.Fetching -> "Downloading"; Stage.Learning -> "Learning"; Stage.Sampling -> "Making a sample" }, c.progress)
        s.converting != null -> Work("Converting ${s.source?.name ?: "your clip"}", "${(s.converting * 100).toInt()}%", s.converting)
        s.reading != null -> Work("Reading your file", "${(s.reading * 100).toInt()}%", s.reading)
        making != null -> Work("Making ${making.name} voice-ready", "${(making.progress * 100).toInt()}%", making.progress)
        else -> null
    }
}

/**
 * Tells Android that something the person started is still being worked on. Without this, Android takes the internet
 * connection away as soon as the screen turns off or another app opens, and may close Undertone altogether.
 */
class WorkService : Service() {
    private val app get() = application as App
    private val scope = MainScope(); private var job: Job? = null; private var last = 0
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "undertone:work").apply { setReferenceCounted(false) } }
    private val notes get() = getSystemService(NotificationManager::class.java)
    override fun onBind(i: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        last = startId
        notes.createNotificationChannel(NotificationChannel("work", "Cloning and converting", NotificationManager.IMPORTANCE_LOW)); notes.createNotificationChannel(NotificationChannel("done", "Finished", NotificationManager.IMPORTANCE_DEFAULT))
        try { ServiceCompat.startForeground(this, 3, notice(Work("Working", "", 0f)), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0) } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        awake.acquire(6 * 3600_000L); notes.cancel(4)
        if (job == null) job = scope.launch { app.work().distinctUntilChanged().conflate().collect { w -> if (w == null) { over(); stopSelf(last) } else notes.notify(3, notice(w)); delay(700) } }
        return START_NOT_STICKY
    }
    private fun page(clone: Boolean) = PendingIntent.getActivity(this, if (clone) 1 else 0, Intent(this, MainActivity::class.java).apply { if (clone) action = CLONING }, PendingIntent.FLAG_IMMUTABLE)
    private fun notice(w: Work) = NotificationCompat.Builder(this, "work").setSmallIcon(R.drawable.ic_face).setContentTitle(w.title).setContentText(w.text).setProgress(1000, (w.progress * 1000).toInt(), false)
        .setOngoing(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).setContentIntent(page(app.clone.step.value is CloneJob.Step.Working)).build()

    /** Says how it ended, unless the person is looking at the app anyway. */
    private fun over() {
        if (app.visible) return
        val c = app.clone.step.value; val s = app.studio.state.value
        val (title, text) = when {
            c is CloneJob.Step.Done -> "The voice is ready" to "Tap to hear it and give it a name."
            c is CloneJob.Step.Failed -> (if (c.again) "Learning a voice is on hold" else "That clip didn't work") to c.why
            s.done != null -> "${s.done.nameWithoutExtension.split("_", limit = 3).last()} is ready" to "Tap to play or share it."
            s.note != null -> "Undertone stopped" to s.note
            else -> return
        }
        notes.notify(4, NotificationCompat.Builder(this, "done").setSmallIcon(R.drawable.ic_face).setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(page(c is CloneJob.Step.Done || c is CloneJob.Step.Failed)).build())
    }
    /** Android allows six hours at a stretch. What's left waits until the app is opened again. */
    override fun onTimeout(startId: Int, fgsType: Int) { app.clone.run { if (step.value is CloneJob.Step.Working) pause() }; stopSelf() }
    override fun onDestroy() { scope.cancel(); if (awake.isHeld) awake.release(); super.onDestroy() }
    companion object { const val CLONING = "app.undertone.CLONING" }
}
