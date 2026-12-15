package com.soultechnologies.soulmind

import ai.onnxruntime.*
import java.nio.LongBuffer

// CATT encoder-decoder diacritizer (Apache-2.0), ONNX through onnxruntime.
class Catt(encPath: String, decPath: String) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(8) }
    private val enc: OrtSession = env.createSession(encPath, opts)
    private val dec: OrtSession = env.createSession(decPath, opts)

    private fun padMask(a: LongArray, aPad: Long, b: LongArray, bPad: Long): Array<Array<Array<BooleanArray>>> =
        Array(1) { Array(1) { Array(a.size) { i -> BooleanArray(b.size) { j -> a[i] != aPad && b[j] != bPad } } } }

    private fun trgMask(t: LongArray): Array<Array<Array<BooleanArray>>> =
        Array(1) { Array(1) { Array(t.size) { i -> BooleanArray(t.size) { j -> t[i] != 0L && t[j] != 0L && j <= i } } } }

    private fun srcTrgMask(t: LongArray, src: LongArray): Array<Array<Array<BooleanArray>>> =
        Array(1) { Array(1) { Array(t.size) { i -> BooleanArray(src.size) { j -> t[i] != 0L && src[j] != 0L } } } }

    fun diacritize(text: String): String {
        val (idsList, _) = CattTokenizer.encode(text)
        val ids = idsList.map { it.toLong() }.toLongArray()
        val L = ids.size
        if (L < 3) return text
        val src = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, L.toLong()))
        val srcMask = OnnxTensor.createTensor(env, padMask(ids, 0L, ids, 0L))
        val encRes = enc.run(mapOf("src" to src, "src_mask" to srcMask))
        val encVal = (encRes.get(0) as OnnxTensor).value
        encRes.close(); src.close(); srcMask.close()
        val encT = OnnxTensor.createTensor(env, encVal)
        val trg = ArrayList<Long>(L); trg.add(1L)
        for (step in 0 until L - 1) {
            val t = trg.toLongArray()
            val trgT = OnnxTensor.createTensor(env, LongBuffer.wrap(t), longArrayOf(1, t.size.toLong()))
            val tm = OnnxTensor.createTensor(env, trgMask(t))
            val stm = OnnxTensor.createTensor(env, srcTrgMask(t, ids))
            val r = dec.run(mapOf("trg" to trgT, "enc_src" to encT, "trg_mask" to tm, "src_trg_mask" to stm))
            @Suppress("UNCHECKED_CAST")
            val logits = (r.get(0) as OnnxTensor).value as Array<Array<FloatArray>>
            val row = logits[0][t.size - 1]
            var best = 0; var bv = row[0]
            for (k in 1 until row.size) if (row[k] > bv) { bv = row[k]; best = k }
            r.close(); trgT.close(); tm.close(); stm.close()
            trg.add(best.toLong())
            for (j in 0 until minOf(trg.size, L)) if (ids[j] == 3L) trg[j] = 3L
        }
        encT.close()
        return CattTokenizer.decode(idsList, trg.map { it.toInt() })
    }

    fun trgIds(text: String): List<Int> {
        val (idsList, _) = CattTokenizer.encode(text)
        val ids = idsList.map { it.toLong() }.toLongArray()
        val L = ids.size
        val src = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, L.toLong()))
        val srcMask = OnnxTensor.createTensor(env, padMask(ids, 0L, ids, 0L))
        val encRes = enc.run(mapOf("src" to src, "src_mask" to srcMask))
        val encVal = (encRes.get(0) as OnnxTensor).value
        encRes.close(); src.close(); srcMask.close()
        val encT = OnnxTensor.createTensor(env, encVal)
        val trg = ArrayList<Long>(L); trg.add(1L)
        for (step in 0 until L - 1) {
            val t = trg.toLongArray()
            val trgT = OnnxTensor.createTensor(env, LongBuffer.wrap(t), longArrayOf(1, t.size.toLong()))
            val tm = OnnxTensor.createTensor(env, trgMask(t))
            val stm = OnnxTensor.createTensor(env, srcTrgMask(t, ids))
            val r = dec.run(mapOf("trg" to trgT, "enc_src" to encT, "trg_mask" to tm, "src_trg_mask" to stm))
            @Suppress("UNCHECKED_CAST")
            val logits = (r.get(0) as OnnxTensor).value as Array<Array<FloatArray>>
            val row = logits[0][t.size - 1]
            var best = 0; var bv = row[0]
            for (k in 1 until row.size) if (row[k] > bv) { bv = row[k]; best = k }
            r.close(); trgT.close(); tm.close(); stm.close()
            trg.add(best.toLong())
            for (j in 0 until minOf(trg.size, L)) if (ids[j] == 3L) trg[j] = 3L
        }
        encT.close()
        return trg.map { it.toInt() }
    }

    override fun close() { enc.close(); dec.close(); opts.close() }
}
