package app.undertone.guest;

import android.media.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The buffer an app reads its microphone into, seen as 16-bit samples whatever its real type. */
abstract class Sound {
    /** How many samples a return value of AudioRecord.read() stands for. */
    int samples(int read) { return read; }
    abstract int get(int i);
    abstract void set(int i, int v);

    static Sound of(final short[] b, final int from) {
        return new Sound() { int get(int i) { return b[from + i]; } void set(int i, int v) { b[from + i] = (short) v; } };
    }
    static Sound of(final float[] b, final int from) {
        return new Sound() { int get(int i) { return whole(b[from + i]); } void set(int i, int v) { b[from + i] = v / 32768f; } };
    }
    static Sound of(byte[] b, int from, int encoding) { return bytes(ByteBuffer.wrap(b), from, encoding); }
    /** Android fills a ByteBuffer from its very start, whatever its position. */
    static Sound of(ByteBuffer b, int encoding) { return bytes(b.duplicate(), 0, encoding); }

    private static Sound bytes(final ByteBuffer b, final int from, int encoding) {
        b.clear(); b.order(ByteOrder.nativeOrder());
        if (encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_DEFAULT) return new Sound() {
            int samples(int read) { return read / 2; }
            int get(int i) { return b.getShort(from + i * 2); }
            void set(int i, int v) { b.putShort(from + i * 2, (short) v); }
        };
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) return new Sound() {
            int samples(int read) { return read / 4; }
            int get(int i) { return whole(b.getFloat(from + i * 4)); }
            void set(int i, int v) { b.putFloat(from + i * 4, v / 32768f); }
        };
        if (encoding == AudioFormat.ENCODING_PCM_8BIT) return new Sound() {
            int get(int i) { return ((b.get(from + i) & 0xff) - 128) << 8; }
            void set(int i, int v) { b.put(from + i, (byte) ((v >> 8) + 128)); }
        };
        return null; // compressed or unusual formats are left alone
    }
    private static int whole(float v) { return Math.max(-32768, Math.min(32767, Math.round(v * 32768f))); }

    byte[] mono(int n, int channels) {
        byte[] out = new byte[n / channels * 2];
        for (int f = 0; f < n / channels; f++) {
            int s = 0; for (int c = 0; c < channels; c++) s += get(f * channels + c);
            s /= channels; out[f * 2] = (byte) s; out[f * 2 + 1] = (byte) (s >> 8);
        }
        return out;
    }
    /** Puts mono sound back in every channel. Missing sound becomes silence. */
    void fill(byte[] mono, int n, int channels) {
        for (int i = 0; i < n; i++) { int f = i / channels; set(i, mono != null && f * 2 + 1 < mono.length ? (short) ((mono[f * 2] & 0xff) | mono[f * 2 + 1] << 8) : 0); }
    }
}
