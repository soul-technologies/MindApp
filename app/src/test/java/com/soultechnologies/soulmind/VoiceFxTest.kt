package com.soultechnologies.soulmind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three audio controls must change the samples in the way the screen promises. */
class VoiceFxTest {

    private val rate = 24000

    private fun tone(seconds: Float, amp: Float = 0.3f): FloatArray {
        val n = (rate * seconds).toInt()
        return FloatArray(n) { i -> (amp * kotlin.math.sin(2.0 * Math.PI * 220.0 * i / rate)).toFloat() }
    }

    private fun silence(seconds: Float): FloatArray = FloatArray((rate * seconds).toInt())

    private fun rms(a: FloatArray): Float {
        if (a.isEmpty()) return 0f
        var s = 0.0
        for (v in a) s += v.toDouble() * v
        return Math.sqrt(s / a.size).toFloat()
    }

    private fun peak(a: FloatArray): Float {
        var p = 0f
        for (v in a) { val x = if (v < 0) -v else v; if (x > p) p = x }
        return p
    }

    @Test
    fun volumeScalesAndClamps() {
        val t = tone(0.2f, 0.3f)
        val doubled = VoiceFx.gain(t, 2f)
        assertEquals(rms(t) * 2f, rms(doubled), 0.02f)

        val loud = VoiceFx.gain(tone(0.2f, 0.8f), 4f)
        assertTrue("must not exceed full scale", peak(loud) <= 1.0f)
    }

    @Test
    fun pausesShortenButToneStays() {
        val signal = tone(0.3f) + silence(1.0f) + tone(0.3f)
        val trimmed = VoiceFx.trimPauses(signal, rate, 1f)
        assertTrue("silence must be shorter", trimmed.size < signal.size)
        // 1 s of silence, at the hardest setting, keeps 40% of it: about 0.4 s goes away.
        val removed = (signal.size - trimmed.size) / rate.toFloat()
        assertTrue("removed about 0.6 s, was $removed", removed in 0.4f..0.7f)
        assertTrue("the tone itself must survive", rms(trimmed) > 0.1f)
    }

    @Test
    fun aShortGapInsideAWordIsLeftAlone() {
        val signal = tone(0.2f) + silence(0.05f) + tone(0.2f)
        val trimmed = VoiceFx.trimPauses(signal, rate, 1f)
        assertEquals("50 ms gaps are inside words, not between them", signal.size, trimmed.size)
    }

    @Test
    fun calmEvensesLoudness() {
        val loud = tone(0.3f, 0.6f)
        val quiet = tone(0.3f, 0.08f)
        val signal = loud + quiet
        val calmed = VoiceFx.compress(signal, rate, 1f)

        fun rmsOf(a: FloatArray, from: Int, to: Int): Float {
            var s = 0.0
            for (i in from until to) s += a[i].toDouble() * a[i]
            return Math.sqrt(s / (to - from)).toFloat()
        }
        val half = loud.size
        val beforeRatio = rmsOf(signal, half, signal.size) / rmsOf(signal, 0, half)
        val afterRatio = rmsOf(calmed, half, calmed.size) / rmsOf(calmed, 0, half)
        assertTrue("quiet part must come up relative to the loud one ($beforeRatio -> $afterRatio)",
            afterRatio > beforeRatio)
        assertTrue("no peak may clip", peak(calmed) <= 1.0f)
    }

    @Test
    fun zeroAmountsChangeNothing() {
        val signal = tone(0.2f) + silence(0.5f)
        val same = VoiceFx.apply(signal, rate, 1f, 0f, 0f)
        assertEquals(signal.size, same.size)
        assertEquals(rms(signal), rms(same), 0.0001f)
    }
}
