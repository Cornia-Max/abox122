package app.undertone.calls

import android.net.Uri

/** A web page that gets the converted voice as its microphone. Only this exact origin receives it. */
data class CallSite(val name: String, val url: String) {
    val origin: String get() = Uri.parse(url).let { "https://${it.host}" + if (it.port > 0) ":${it.port}" else "" }
    companion object {
        val Discord = CallSite("Discord", "https://discord.com/app")
        val Jitsi = CallSite("Jitsi Meet", "https://meet.jit.si/")
        val Test = CallSite("Test call", "https://appassets.androidplatform.net/assets/calls/test.html")
        fun parse(text: String): CallSite? {
            val u = Uri.parse(text.trim().let { if ("://" in it) it else "https://$it" })
            val host = u.host ?: return null
            return if (u.scheme != "https" || '.' !in host) null else CallSite(host.removePrefix("www."), u.toString())
        }
    }
}
