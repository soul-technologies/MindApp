package com.soultechnologies.soulmind

import ai.onnxruntime.*
import java.nio.LongBuffer

// tiny-voca Levantine neural voice (Apache-2.0), 24 kHz, ONNX through onnxruntime.
class Tts(modelPath: String) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
    private val session: OrtSession = env.createSession(modelPath, opts)

    /** ids: symbol ids including <bos>/<eos>; stress: 0/1 per id. Returns (audio 24 kHz mono, durations). */
    fun synth(ids: List<Int>, stress: List<Int>, voice: Int = 1, speed: Float = 1f, pitchRange: Float = 1f): Pair<FloatArray, LongArray> {
        val t = ids.map { it.toLong() }.toLongArray()
        val s = stress.map { it.toLong() }.toLongArray()
        val tok = OnnxTensor.createTensor(env, LongBuffer.wrap(t), longArrayOf(1, t.size.toLong()))
        val str = OnnxTensor.createTensor(env, LongBuffer.wrap(s), longArrayOf(1, s.size.toLong()))
        val voi = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(voice.toLong())), longArrayOf(1))
        val spd = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1))
        val pit = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(pitchRange)), longArrayOf(1))
        val r = session.run(mapOf("tokens" to tok, "stress" to str, "voice" to voi, "speed" to spd, "pitch_range" to pit))
        @Suppress("UNCHECKED_CAST")
        val audio = (r.get(0) as OnnxTensor).value as Array<FloatArray>
        val dur = ((r.get(1) as OnnxTensor).value as Array<LongArray>)[0]
        r.close(); tok.close(); str.close(); voi.close(); spd.close(); pit.close()
        return Pair(audio[0], dur)
    }

    override fun close() { session.close(); opts.close() }
}
