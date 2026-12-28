package app.undertone.testcall;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.*;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.nio.*;
import java.util.*;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;

/** Calls itself over WebRTC, or reads the microphone directly, and logs what it hears: loudness and pitch, once a second. */
public class Main extends Activity {
    static final String TAG = "TestCall";
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); TextView t = new TextView(this); t.setText("Test call"); setContentView(t);
        Log.i(TAG, "low latency: " + getPackageManager().hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY));
        String how = getIntent().getStringExtra("how"); if (how == null) how = "webrtc";
        if (how.equals("webrtc")) call(); else { final String h = how; new Thread(() -> direct(h)).start(); }
    }

    private void direct(String how) {
        int rate = 44100, channels = how.equals("short") ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO; boolean f = how.startsWith("float"); int n = rate / 50 * (channels == AudioFormat.CHANNEL_IN_STEREO ? 2 : 1);
        AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, channels, f ? AudioFormat.ENCODING_PCM_FLOAT : AudioFormat.ENCODING_PCM_16BIT, 65536);
        r.startRecording(); short[] s = new short[n]; float[] x = new float[n]; byte[] by = new byte[n * 2 + 8]; ByteBuffer d = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder());
        Ear ear = new Ear(how, rate);
        for (int i = 0; i < 50 * 40 && !isDestroyed(); i++) {
            float[] y = new float[n]; int got;
            switch (how) {
                case "short": got = r.read(s, 0, n); for (int k = 0; k < got; k++) y[k] = s[k] / 32768f; float[] left = new float[n / 2]; for (int k = 0; k < n / 2; k++) left[k] = y[k * 2]; y = left; break;
                case "float": got = r.read(x, 0, n, AudioRecord.READ_BLOCKING); for (int k = 0; k < got; k++) y[k] = x[k]; break;
                case "byte": got = r.read(by, 8, n * 2, AudioRecord.READ_BLOCKING); ShortBuffer sb = ByteBuffer.wrap(by, 8, n * 2).slice().order(ByteOrder.nativeOrder()).asShortBuffer(); for (int k = 0; k < got / 2; k++) y[k] = sb.get(k) / 32768f; break;
                default: got = r.read(d, n * 2); for (int k = 0; k < got / 2; k++) y[k] = d.getShort(k * 2) / 32768f;
            }
            if (got <= 0) { Log.e(TAG, how + " read " + got); break; }
            ear.hear(y);
        }
        r.stop(); r.release();
    }

    private void call() {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(getApplicationContext()).createInitializationOptions());
        final Ear ear = new Ear("webrtc", 48000);
        JavaAudioDeviceModule adm = JavaAudioDeviceModule.builder(getApplicationContext()).setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false).setSampleRate(48000)
            .setSamplesReadyCallback(a -> { ShortBuffer sb = ByteBuffer.wrap(a.getData()).order(ByteOrder.nativeOrder()).asShortBuffer(); float[] y = new float[sb.remaining()]; for (int i = 0; i < y.length; i++) y[i] = sb.get(i) / 32768f; ear.hear(y); }).createAudioDeviceModule();
        PeerConnectionFactory f = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory();
        PeerConnection[] p = new PeerConnection[2];
        for (int i = 0; i < 2; i++) { final int me = i; p[i] = f.createPeerConnection(new PeerConnection.RTCConfiguration(new ArrayList<>()), new Quiet() {
            @Override public void onIceCandidate(IceCandidate c) { p[1 - me].addIceCandidate(c); }
            @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) { Log.i(TAG, "side " + me + " " + s); } }); }
        p[0].addTrack(f.createAudioTrack("mic", f.createAudioSource(new MediaConstraints())));
        p[0].createOffer(new Sdp() { @Override public void onCreateSuccess(SessionDescription o) { p[0].setLocalDescription(new Sdp(), o); p[1].setRemoteDescription(new Sdp() { @Override public void onSetSuccess() {
            p[1].createAnswer(new Sdp() { @Override public void onCreateSuccess(SessionDescription a) { p[1].setLocalDescription(new Sdp(), a); p[0].setRemoteDescription(new Sdp(), a); } }, new MediaConstraints()); } }, o); } }, new MediaConstraints());
    }

    /** Logs loudness and pitch (from zero crossings) of each second. */
    static class Ear {
        final String how; final int rate; int n, crossings; double sum; float last;
        Ear(String how, int rate) { this.how = how; this.rate = rate; }
        void hear(float[] x) {
            for (float v : x) { sum += v * v; if (last < 0 && v >= 0) crossings++; last = v; }
            n += x.length; if (n >= rate) { Log.i(TAG, String.format(Locale.US, "%s heard rms=%.3f hz=%.0f", how, Math.sqrt(sum / n), crossings * (double) rate / n)); n = 0; crossings = 0; sum = 0; }
        }
    }
    static class Sdp implements SdpObserver { public void onCreateSuccess(SessionDescription s) {} public void onSetSuccess() {} public void onCreateFailure(String e) { Log.e(TAG, "sdp " + e); } public void onSetFailure(String e) { Log.e(TAG, "sdp " + e); } }
    static class Quiet implements PeerConnection.Observer {
        public void onSignalingChange(PeerConnection.SignalingState s) {} public void onIceConnectionChange(PeerConnection.IceConnectionState s) {} public void onIceConnectionReceivingChange(boolean b) {}
        public void onIceGatheringChange(PeerConnection.IceGatheringState s) {} public void onIceCandidate(IceCandidate c) {} public void onIceCandidatesRemoved(IceCandidate[] c) {}
        public void onAddStream(MediaStream s) {} public void onRemoveStream(MediaStream s) {} public void onDataChannel(DataChannel d) {} public void onRenegotiationNeeded() {}
    }
}
