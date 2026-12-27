package app.undertone.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer

const val SAMPLE_RATE = 16_000
const val CHUNK = 2_560 // 160 ms
const val EMBEDDING = 256

/** A target voice prepared for the decoder: its 256-number voiceprint plus the timbre memory derived from it. */
class Timbre(val embedding: FloatArray, val keys: FloatArray, val values: FloatArray)

/** The MeanVC2 graphs. [load] returns a model file by name, so tests can run the same code on a desktop JVM. */
class VoiceModels(threads: Int, private val load: (String) -> ByteArray) : Closeable {
    val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private fun open(name: String, threads: Int) = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        it.setInterOpNumThreads(1)
        env.createSession(load(name), it)
    }

    val fbank = open("fbank.onnx", 1)
    val asr = open("asr.int8.onnx", threads)
    val dit = open("dit.int8.onnx", threads)
    val vocoder = open("vocos.int8.onnx", threads)

    /** Runs once per voice, so the graph is opened only while it is needed. */
    fun timbre(embedding: FloatArray): Timbre = open("gtm.onnx", 1).use { gtm ->
        tensor(embedding, 1, EMBEDDING.toLong()).use { e ->
            gtm.run(mapOf("spks" to e)).use { r -> Timbre(embedding, floats(r, 0), floats(r, 1)) }
        }
    }

    fun tensor(data: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
    fun scalar(v: Long): OnnxTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(v)), longArrayOf())
    fun floats(r: OrtSession.Result, i: Int): FloatArray {
        val b = (r.get(i) as OnnxTensor).floatBuffer
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    override fun close() { fbank.close(); asr.close(); dit.close(); vocoder.close() }
}

/** A growable float queue. */
class FloatQueue(capacity: Int = 4096) {
    private var data = FloatArray(capacity)
    private var head = 0
    var size = 0; private set

    fun add(x: FloatArray, from: Int = 0, count: Int = x.size) {
        if (head + size + count > data.size) {
            val next = if (size + count > data.size) FloatArray((size + count) * 2) else data
            System.arraycopy(data, head, next, 0, size); data = next; head = 0
        }
        System.arraycopy(x, from, data, head + size, count); size += count
    }
    fun peek(count: Int, offset: Int = 0) = data.copyOfRange(head + offset, head + offset + count)
    fun drop(count: Int) { head += count; size -= count }
    fun take(count: Int) = peek(count).also { drop(count) }
    fun clear() { head = 0; size = 0 }
}
