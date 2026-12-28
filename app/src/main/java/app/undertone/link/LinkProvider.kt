package app.undertone.link

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import app.undertone.App
import app.undertone.live.Guest

/** The door voice-ready apps knock on. Android starts Undertone for them if it isn't running. */
class LinkProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context!!.applicationContext as App; app.awaitReady()
        // Only apps made voice-ready on this phone carry the right signature. Anyone else is turned away.
        val guest = app.links.guest(Binder.getCallingUid()) ?: return null
        return Bundle().apply { putBinder("mic", MicLink(app, guest, Binder.getCallingUid())) }
    }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(u: Uri) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** One app's line to the voice. The other end is `app.undertone.guest.Home`. */
class MicLink(private val app: App, private val guest: Guest, private val uid: Int) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION || reply == null) return super.onTransact(code, data, reply, flags)
        if (getCallingUid() != uid) throw SecurityException("Not your microphone")
        val rate = data.readInt(); val pcm = data.createByteArray() ?: ByteArray(0)
        val back = app.live.swap(this, guest, rate.coerceIn(8000, 192_000), pcm)
        reply.writeNoException(); reply.writeInt(if (back != null) 1 else 0); if (back != null) reply.writeByteArray(back)
        return true
    }
}
