package app.undertone.link

import app.undertone.engine.*
import app.undertone.live.Feed
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Another app's microphone on its way through the voice. The app hands over a few milliseconds at a time and must get
 * the same amount back at once, while the engine works in larger steps, so there is a queue on either side of it.
 */
class Relay(val owner: Any, val rate: Int, private val cushion: () -> Int = { 0 }, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) : Feed {
    private val up = Resampler(rate, SAMPLE_RATE); private val down = Resampler(SAMPLE_RATE, rate)
    private val gathered = FloatQueue(); private val chunks = LinkedBlockingQueue<FloatArray>(); private val out = FloatQueue()
    @Volatile private var heard = now(); @Volatile private var lost = false
    /** Samples of the new voice waiting to be handed over. */
    internal val held get() = synchronized(out) { out.size }
    /** How much is left in hand when skipping. Grows when the sound runs out, and shrinks again when all stays well. */
    private var reserve = rate / 25 // 40 ms
    /** What the person asked to have in hand at all times, on top of that. */
    private val extra get() = cushion() * (rate / 1000)
    private var playing = false; private var least = Int.MAX_VALUE; private var since = 0; private var calm = 0; private var limit = 6

    /** Nothing has come in for a while: the app has closed its microphone. */
    val quiet get() = now() - heard > 1500

    fun swap(pcm: ByteArray): ByteArray {
        heard = now()
        val n = pcm.size / 2; val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        gathered.add(up.push(FloatArray(n) { b.getShort(it * 2) / 32768f }))
        limit = maxOf(limit, 6 + gathered.size / CHUNK) // some apps read a whole second at a time
        while (gathered.size >= CHUNK) { chunks.add(gathered.take(CHUNK)); if (chunks.size > limit) { chunks.poll(); lost = true } }
        val y = synchronized(out) { play(n) }
        return ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN).apply { for (v in y) putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort()) }.array()
    }

    /**
     * The voice arrives in steps, and playing starts with the first. If a step comes late there is a gap, and from then on
     * that much more is in hand. What is never needed gets skipped in a pause, where nobody hears it, so the delay stays short.
     */
    private fun play(n: Int): FloatArray {
        if (!playing) {
            if (out.size < n + rate / 25 + extra) return FloatArray(n)
            playing = true; least = Int.MAX_VALUE; since = 0
            return ramp(out.take(n), true)
        }
        if (out.size < n) { playing = false; calm = 0; reserve = minOf(reserve * 3 / 2, rate / 4); return ramp(out.take(out.size), false).copyOf(n) }
        val y = out.take(n)
        least = minOf(least, out.size); since += n; calm += n
        if (calm > rate * 30) { calm = 0; reserve = maxOf(reserve * 4 / 5, rate / 25) }
        // [least] is what was still in hand at the tightest moment of the last seconds.
        if (since > rate * 4) { if (least > reserve + extra + rate / 25) { val skip = minOf(n, least - reserve - extra); if (rms(out.peek(skip)) < .002f) { out.drop(skip); least -= skip } } else { least = Int.MAX_VALUE; since = 0 } }
        return y
    }
    /** Takes the click out of a start or a stop. */
    private fun ramp(x: FloatArray, up: Boolean): FloatArray { val k = minOf(x.size, rate / 200); for (i in 0 until k) { val at = if (up) i else x.size - 1 - i; x[at] *= i / k.toFloat() }; return x }

    override fun next(open: () -> Boolean): FloatArray? { while (open() && !quiet) chunks.poll(200, TimeUnit.MILLISECONDS)?.let { return it }; return null }
    override fun put(y: FloatArray) { val z = down.push(y); synchronized(out) { out.add(z) } }
    override val waiting get() = chunks.size
    override fun behind() = lost.also { lost = false }
    override fun close() {}
}
