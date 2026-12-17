package com.soultechnologies.soulmind

/**
 * What happens to the audio after the voice model has made it, and before it is played.
 *
 * Three things the settings screen controls, all of them on the samples themselves, so they work
 * the same for the phone's voice and for any model we add later:
 *
 *   volume  — a plain gain
 *   pauses  — silence between words and clauses is shortened
 *   calm    — even loudness (compressor), no peaks, no sudden emphasis
 *
 * Nothing here invents sound: it only scales, cuts silence, or evens out what is already there.
 */
object VoiceFx {

    /** A plain gain, clamped so a boosted signal cannot wrap around. */
    fun gain(samples: FloatArray, g: Float): FloatArray {
        if (g == 1f) return samples
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            var v = samples[i] * g
            if (v > 1f) v = 1f
            if (v < -1f) v = -1f
            out[i] = v
        }
        return out
    }

    /**
     * Shortens the silence between words and clauses. `amount` 0 keeps everything, 1 cuts the
     * hardest (a run of silence keeps 40% of its length). Measured design: 20 ms windows, a window
     * is silent below -38 dBFS, and only runs of 110 ms or longer are touched, so the natural gap
     * inside a word is never eaten.
     */
    fun trimPauses(samples: FloatArray, rate: Int, amount: Float): FloatArray {
        if (amount <= 0f || samples.isEmpty() || rate <= 0) return samples
        val win = (rate * 20 / 1000).coerceAtLeast(1)
        val minRun = (rate * 110 / 1000).coerceAtLeast(win)
        val threshold = 0.0126f                     // -38 dBFS
        val keep = 1f - 0.6f * amount.coerceIn(0f, 1f)

        val out = ArrayList<Float>(samples.size)
        var i = 0
        var silentRun = 0
        var runStart = 0
        while (i < samples.size) {
            val end = (i + win).coerceAtMost(samples.size)
            var peak = 0f
            for (k in i until end) {
                val a = if (samples[k] < 0) -samples[k] else samples[k]
                if (a > peak) peak = a
            }
            val silent = peak < threshold
            if (silent) {
                if (silentRun == 0) runStart = i
                silentRun += end - i
            } else {
                if (silentRun >= minRun) {
                    val keepLen = (silentRun * keep).toInt()
                    for (k in 0 until keepLen) out.add(samples[runStart + k])
                } else if (silentRun > 0) {
                    for (k in runStart until i) out.add(samples[k])
                }
                silentRun = 0
                for (k in i until end) out.add(samples[k])
            }
            i = end
        }
        if (silentRun >= minRun) {
            val keepLen = (silentRun * keep).toInt()
            for (k in 0 until keepLen) out.add(samples[runStart + k])
        } else if (silentRun > 0) {
            for (k in runStart until samples.size) out.add(samples[k])
        }
        return out.toFloatArray()
    }

    /**
     * Evens out loudness: quiet parts come up, peaks come down, so the voice stops punching.
     * `amount` 0 is a straight pass-through; 1 is a 4:1 compressor with a -24 dB threshold.
     */
    fun compress(samples: FloatArray, rate: Int, amount: Float): FloatArray {
        if (amount <= 0f || samples.isEmpty() || rate <= 0) return samples
        val a = amount.coerceIn(0f, 1f)
        val threshold = 0.063f                     // -24 dBFS
        val ratio = 1f + 3f * a                    // 1:1 .. 4:1
        val attack = kotlin.math.exp(-1f / (rate * 0.010f)).toFloat()
        val release = kotlin.math.exp(-1f / (rate * 0.150f)).toFloat()
        val makeup = 1f + 0.8f * a
        val out = FloatArray(samples.size)
        var env = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val mag = if (x < 0) -x else x
            env = if (mag > env) attack * env + (1 - attack) * mag else release * env + (1 - release) * mag
            var g = 1f
            if (env > threshold) {
                val over = env / threshold
                g = Math.pow(over.toDouble(), (1.0 / ratio - 1.0)).toFloat()
            }
            var v = x * g * makeup
            if (v > 1f) v = 1f
            if (v < -1f) v = -1f
            out[i] = v
        }
        return out
    }

    /** Everything the settings screen asks for, in the order it makes sense. */
    fun apply(samples: FloatArray, rate: Int, volume: Float, pauseTrim: Float, calm: Float): FloatArray {
        var s = samples
        s = trimPauses(s, rate, pauseTrim)
        s = compress(s, rate, calm)
        s = gain(s, volume)
        return s
    }
}
