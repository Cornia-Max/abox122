package app.undertone.link

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import app.undertone.App
import app.undertone.MainActivity
import app.undertone.R
import app.undertone.live.Guest
import com.android.apksig.ApkSigner
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

/** The apps on this phone that use the microphone, and the work of making one voice-ready. */
class Links(private val app: App) {
    /** Original: as its maker ships it. Making: being copied. Made: the copy waits to replace it. Ready: installed and linked. */
    enum class Stage { Original, Making, Made, Swapping, Ready }
    data class Entry(val id: String, val name: String, val stage: Stage, val progress: Float = 0f, val note: String? = null)

    private val state = MutableStateFlow<List<Entry>?>(null)
    /** Null until the phone's apps have been listed once. */
    val apps: StateFlow<List<Entry>?> = state
    private val pm = app.packageManager
    private val waiting = File(app.filesDir, "ready").apply { mkdirs() }
    private var job: Job? = null

    init { watch() }

    // The list ---------------------------------------------------------------------------------------------------

    fun refresh() = app.scope.launch {
        if (shown) return@launch
        val found = withContext(Dispatchers.IO) {
            val made = waiting.listFiles().orEmpty().filter { File(it, INFO).exists() }.associateBy { it.name }
            val here = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter(::eligible).map { p ->
                Entry(p.packageName, p.applicationInfo!!.loadLabel(pm).toString(), if (ours(p.packageName)) Stage.Ready else if (p.packageName in made) Stage.Made else Stage.Original)
            }
            // Removed, but its replacement isn't in yet.
            val gone = made.filterKeys { id -> here.none { it.id == id } }.map { (id, d) -> Entry(id, JSONObject(File(d, INFO).readText()).getString("name"), Stage.Made) }
            (here + gone).sortedWith(compareBy({ it.stage == Stage.Original }, { KNOWN.indexOf(it.id).let { i -> if (i < 0) KNOWN.size else i } }, { it.name.lowercase() }))
        }
        state.update { old -> found.map { e -> old?.find { it.id == e.id }?.let { o -> if (o.stage == Stage.Making || (o.stage == Stage.Swapping && e.stage == Stage.Made)) o else e.copy(note = o.note) } ?: e } }
    }
    /** For drawing the screens without a phone full of apps. */
    internal fun show(l: List<Entry>) { shown = true; state.value = l }
    private var shown = false
    private fun eligible(p: PackageInfo): Boolean {
        val a = p.applicationInfo ?: return false
        return p.packageName != app.packageName && a.flags and ApplicationInfo.FLAG_SYSTEM == 0 && p.requestedPermissions.orEmpty().contains(android.Manifest.permission.RECORD_AUDIO)
    }
    private fun change(id: String, f: (Entry) -> Entry) = state.update { l -> l?.map { if (it.id == id) f(it) else it } }

    /** The app behind [uid], if Undertone made it. */
    fun guest(uid: Int): Guest? = pm.getPackagesForUid(uid)?.firstOrNull(::ours)?.let { id -> Guest(id, runCatching { pm.getApplicationInfo(id, 0).loadLabel(pm).toString() }.getOrDefault(id)) }
    private fun ours(id: String): Boolean {
        val c = certificate() ?: return false
        return runCatching { PackageInfoCompat.hasSignatures(pm, id, mapOf(c.encoded to PackageManager.CERT_INPUT_RAW_X509), true) }.getOrDefault(false)
    }

    // Making a copy ----------------------------------------------------------------------------------------------

    fun make(id: String) {
        if (job?.isActive == true) return
        change(id) { it.copy(stage = Stage.Making, progress = 0f, note = null) }; app.keepGoing()
        job = app.scope.launch {
            val dir = File(waiting, id)
            val r = withContext(Dispatchers.Default) { runCatching {
                val a = pm.getApplicationInfo(id, 0); val apks = (listOf(a.sourceDir) + a.splitSourceDirs.orEmpty()).map(::File)
                if (waiting.usableSpace < apks.sumOf { it.length() } * 3) throw Maker.CantChange("There isn't enough free space on this phone to make a copy.")
                val guest = app.assets.open("guest.dex").use { it.readBytes() }
                Maker(guest, signer(), Build.VERSION.SDK_INT).make(apks, dir) { p -> ensureActive(); change(id) { it.copy(progress = p) } }
                File(dir, INFO).writeText(JSONObject().put("name", a.loadLabel(pm).toString()).toString())
            } }
            if (r.isFailure) dir.deleteRecursively()
            change(id) { e -> r.fold({ e.copy(stage = Stage.Made) }, { x -> e.copy(stage = Stage.Original, note = (x as? Maker.CantChange)?.message ?: "That didn't work: ${x.message ?: x.javaClass.simpleName}. ${e.name} is untouched.") }) }
        }
    }
    fun cancel(id: String) {
        job?.cancel()
        app.scope.launch { job?.join(); withContext(Dispatchers.IO) { File(waiting, id).deleteRecursively() }; change(id) { it.copy(stage = Stage.Original) }; refresh() }
    }

    // Swapping it in ---------------------------------------------------------------------------------------------

    val mayInstall get() = pm.canRequestPackageInstalls()

    /** Android only accepts the copy once the original is gone, so this removes it first. Android asks before each step. */
    fun swap(id: String) {
        change(id) { it.copy(stage = Stage.Swapping, note = null) }
        val installed = runCatching { pm.getPackageInfo(id, 0) }.isSuccess
        if (installed) pm.packageInstaller.uninstall(id, result("removed", id).intentSender) else install(id)
    }
    private fun install(id: String) = app.scope.launch {
        val r = withContext(Dispatchers.IO) { runCatching {
            val files = File(waiting, id).listFiles { f -> f.extension == "apk" }.orEmpty(); check(files.isNotEmpty()) { "the copy is missing" }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(id); setSize(files.sumOf { it.length() }) }
            val n = pm.packageInstaller.createSession(params)
            pm.packageInstaller.openSession(n).use { s ->
                for (f in files) s.openWrite(f.name, 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                s.commit(result("installed", id).intentSender)
            }
        } }
        r.onFailure { x -> change(id) { it.copy(stage = Stage.Made, note = "Android didn't take the new copy: ${x.message}.") } }
    }
    /** Removes the voice-ready copy. The original comes back from the app store. */
    fun remove(id: String) = pm.packageInstaller.uninstall(id, result("dropped", id).intentSender)

    private fun result(what: String, id: String) = PendingIntent.getBroadcast(app, id.hashCode(), Intent(app, LinkReceiver::class.java).setAction(what).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    internal fun heard(i: Intent) {
        val id = i.getStringExtra("id") ?: return
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let { app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> when (i.action) {
                "removed" -> install(id)
                "installed" -> { change(id) { it.copy(stage = Stage.Ready, note = null) }; app.scope.launch { withContext(Dispatchers.IO) { File(waiting, id).deleteRecursively() }; refresh() } }
                else -> refresh()
            }
            else -> if (i.action != "dropped") change(id) { it.copy(stage = Stage.Made, note = if (s == PackageInstaller.STATUS_FAILURE_ABORTED) null else "Android said no: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "no reason given"}.") }
        }
    }

    // The key ----------------------------------------------------------------------------------------------------

    /** Copies are signed with a key that is made on this phone and can't leave it. It is also how Undertone recognises them. */
    @Synchronized private fun signer(): ApkSigner.SignerConfig {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN).setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=Undertone on this phone")).setCertificateSerialNumber(BigInteger.ONE).setCertificateNotBefore(Date(0)).setCertificateNotAfter(Date(4_102_444_800_000)).build())
        }.generateKeyPair()
        known = ks.getCertificate(KEY) as X509Certificate
        return ApkSigner.SignerConfig.Builder("undertone", ks.getKey(KEY, null) as PrivateKey, listOf(known)).build()
    }
    private var known: X509Certificate? = null
    @Synchronized private fun certificate() = known ?: runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getCertificate(KEY) as? X509Certificate }.getOrNull()?.also { known = it }

    // While an app is using the voice ----------------------------------------------------------------------------

    /** Says which app has the voice, with a way to switch it from inside that app. */
    private fun watch() {
        val notes = app.getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("apps", "Voice in other apps", NotificationManager.IMPORTANCE_LOW))
        app.scope.launch { app.live.state.map { Triple(it.guest, it.voiceId, it.inApps) }.distinctUntilChanged().collect { (g, v, on) -> if (g == null) notes.cancel(2) else notes.notify(2, notice(g, app.voices[v].name, on)) } }
        app.scope.launch { app.live.state.map { it.guest != null }.distinctUntilChanged().collectLatest { while (it) { delay(1000); app.live.checkGuest() } } }
    }
    private fun notice(g: Guest, voice: String, on: Boolean) = NotificationCompat.Builder(app, "apps").setSmallIcon(R.drawable.ic_face)
        .setContentTitle(if (on) "You're $voice in ${g.name}" else "You're yourself in ${g.name}").setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(app, 2, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .apply { if (on) addAction(0, "Next voice", press("next")) }.addAction(0, if (on) "Use my own voice" else "Change my voice", press("toggle")).build()
    private fun press(a: String) = PendingIntent.getBroadcast(app, 0, Intent(app, LinkReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val INFO = "info.json"; private const val KEY = "voice-ready"
        /** Calling and chat apps people are most likely looking for come first. */
        private val KNOWN = listOf("com.discord", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.whatsapp", "com.facebook.orca", "com.instagram.android", "com.snapchat.android", "com.zhiliaoapp.musically", "com.viber.voip", "com.skype.raider", "us.zoom.videomeetings", "com.microsoft.teams")
    }
}

/** Answers from Android's installer, and the buttons in the notification. */
class LinkReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext as App
        when (i.action) { "next" -> app.live.next(); "toggle" -> app.live.inApps(!app.live.state.value.inApps); else -> app.links.heard(i) }
    }
}
