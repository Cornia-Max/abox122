package app.undertone.guest;

import android.content.ContentProviderClient;
import android.content.Context;
import android.media.AudioRecord;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

/**
 * The line back to Undertone, where the voice is changed. While Undertone is starting up or has gone missing in the
 * middle of a call the microphone is silent: better a gap than the real voice slipping out.
 */
final class Home {
    static final int SWAP = IBinder.FIRST_CALL_TRANSACTION, LIVE = 1;
    private static final Uri AT = Uri.parse("content://app.undertone.voice.link");

    private static volatile IBinder mic;
    /** Undertone isn't installed, or doesn't know this app. The app then sounds as it always did. */
    private static volatile boolean absent;
    /** Undertone has answered before. From then on, not finding it (say, while it is being updated) means silence, not the real voice. */
    private static boolean met;
    private static boolean opening;
    private static long tried;
    /** Kept open: it tells Android that this app depends on Undertone, so Undertone isn't put to sleep. */
    private static ContentProviderClient line;

    static synchronized void open() {
        long now = SystemClock.elapsedRealtime();
        if (mic != null || opening || (absent && now - tried < 5000)) return;
        opening = true; tried = now;
        Thread t = new Thread("undertone-link") { @Override public void run() { connect(); } };
        t.setDaemon(true); t.start();
    }

    private static void connect() {
        IBinder b = null; boolean known = true;
        try {
            Context c = (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (line != null) { line.release(); line = null; }
            line = c.getContentResolver().acquireUnstableContentProviderClient(AT);
            known = line != null;
            Bundle r = known ? line.call("mic", null, null) : null;
            b = r == null ? null : r.getBinder("mic");
            if (known && b == null) known = false;
            if (b != null) b.linkToDeath(new IBinder.DeathRecipient() { @Override public void binderDied() { mic = null; } }, 0);
        } catch (Throwable e) { b = null; Log.w("Undertone", "Couldn't reach Undertone: " + e); }
        synchronized (Home.class) { mic = b; met |= b != null; absent = !known && !met; opening = false; }
    }

    /** Sends what was just read to Undertone and puts the answer in its place. Never throws: the app must not notice. */
    static int change(AudioRecord r, Sound s, int read) {
        if (read <= 0 || s == null) return read;
        int n = s.samples(read);
        try {
            int channels = Math.max(1, r.getChannelCount());
            IBinder b = mic;
            if (b == null) { open(); if (!absent) s.fill(null, n, channels); return read; }
            Parcel in = Parcel.obtain(), out = Parcel.obtain();
            try {
                in.writeInt(r.getSampleRate()); in.writeByteArray(s.mono(n, channels));
                b.transact(SWAP, in, out, 0); out.readException();
                if (out.readInt() == LIVE) s.fill(out.createByteArray(), n, channels);
            } catch (Exception e) { if (mic == b) mic = null; s.fill(null, n, channels); open(); }
            finally { in.recycle(); out.recycle(); }
        } catch (Throwable e) { Log.w("Undertone", "Left the sound as it was: " + e); }
        return read;
    }
}
