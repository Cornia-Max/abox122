package app.undertone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import app.undertone.ui.Nav
import app.undertone.ui.Root
import app.undertone.ui.Tab

class MainActivity : ComponentActivity() {
    private val nav = Nav()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state); enableEdgeToEdge()
        if (state == null) shared(intent)
        setContent { Root(application as App, nav) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); shared(intent) }
    /** A clip shared from another app opens in Convert, ready to convert. */
    private fun shared(i: Intent?) {
        if (i?.action == WorkService.CLONING) { nav.cloning = true; return }
        if (i?.action != Intent.ACTION_SEND) return
        val uri = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java) ?: return
        if (uri.scheme != "content") return
        nav.tab = Tab.Convert; (application as App).studio.load(uri, fileName(uri))
    }
    override fun onStart() { super.onStart(); (application as App).visible = true }
    override fun onStop() { (application as App).visible = false; super.onStop() }
    fun fileName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.substringBeforeLast('.')?.take(60) ?: "Clip"
}
