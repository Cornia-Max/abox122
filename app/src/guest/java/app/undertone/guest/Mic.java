package app.undertone.guest;

import android.content.pm.PackageManager;
import android.media.AudioRecord;
import android.media.MediaSyncEvent;
import java.nio.ByteBuffer;

/**
 * Stands in for the phone's microphone calls inside another app. Undertone points the app's own calls here when it
 * makes the app voice-ready. Each method does what the original does, then lets {@link Home} change the sound.
 *
 * Everything in this package is copied into other apps, so it is plain Java that needs nothing but Android.
 */
public final class Mic {
    private Mic() {}

    public static void startRecording(AudioRecord r) { Home.open(); r.startRecording(); }
    public static void startRecording(AudioRecord r, MediaSyncEvent e) { Home.open(); r.startRecording(e); }

    public static int read(AudioRecord r, byte[] b, int from, int n) { return Home.change(r, Sound.of(b, from, r.getAudioFormat()), r.read(b, from, n)); }
    public static int read(AudioRecord r, byte[] b, int from, int n, int mode) { return Home.change(r, Sound.of(b, from, r.getAudioFormat()), r.read(b, from, n, mode)); }
    public static int read(AudioRecord r, short[] b, int from, int n) { return Home.change(r, Sound.of(b, from), r.read(b, from, n)); }
    public static int read(AudioRecord r, short[] b, int from, int n, int mode) { return Home.change(r, Sound.of(b, from), r.read(b, from, n, mode)); }
    public static int read(AudioRecord r, float[] b, int from, int n, int mode) { return Home.change(r, Sound.of(b, from), r.read(b, from, n, mode)); }
    public static int read(AudioRecord r, ByteBuffer b, int n) { return Home.change(r, Sound.of(b, r.getAudioFormat()), r.read(b, n)); }
    public static int read(AudioRecord r, ByteBuffer b, int n, int mode) { return Home.change(r, Sound.of(b, r.getAudioFormat()), r.read(b, n, mode)); }

    /**
     * Calling apps skip AudioRecord when the phone offers a faster route to the microphone. Told there is none, they
     * use AudioRecord, which every phone supports.
     */
    public static boolean hasSystemFeature(PackageManager p, String name) { return !fast(name) && p.hasSystemFeature(name); }
    public static boolean hasSystemFeature(PackageManager p, String name, int version) { return !fast(name) && p.hasSystemFeature(name, version); }
    private static boolean fast(String name) { return "android.hardware.audio.low_latency".equals(name) || "android.hardware.audio.pro".equals(name); }
}
