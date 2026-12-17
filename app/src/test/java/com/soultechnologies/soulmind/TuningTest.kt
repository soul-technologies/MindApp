package com.soultechnologies.soulmind

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The shipped defaults are Ahmed's own tuned values: «رجّع الافتراضي» must bring back exactly these,
 * not the older 0.8.4 numbers. This test is the guard, so a later edit cannot quietly change them.
 */
class TuningTest {

    private fun def(key: String): Float =
        Tuning.DEFAULTS.first { it.key == key }.def

    @Test
    fun defaultsAreHisTunedValues() {
        assertEquals(0.90f, def("temp"), 0.0001f)
        assertEquals(20f, def("top_k"), 0.0001f)
        assertEquals(1.00f, def("top_p"), 0.0001f)
        assertEquals(0.00f, def("min_p"), 0.0001f)
        assertEquals(1024f, def("pen_n"), 0.0001f)
        assertEquals(1.20f, def("repeat"), 0.0001f)
        assertEquals(0.10f, def("freq"), 0.0001f)
        assertEquals(0.00f, def("present"), 0.0001f)
        assertEquals(1.00f, def("dry_mult"), 0.0001f)
        assertEquals(2.00f, def("dry_base"), 0.0001f)
        assertEquals(2f, def("dry_len"), 0.0001f)
        assertEquals(1024f, def("dry_n"), 0.0001f)
        assertEquals(3072f, def("ctx"), 0.0001f)
        assertEquals(300f, def("max_new"), 0.0001f)
        assertEquals(4f, def("threads"), 0.0001f)
    }

    @Test
    fun everyKnobIsInTheScreenInOrder() {
        // The getters read the list by position, so the order is part of the contract.
        assertEquals(
            listOf(
                "temp", "top_k", "top_p", "min_p", "pen_n", "repeat", "freq", "present",
                "dry_mult", "dry_base", "dry_len", "dry_n", "ctx", "max_new", "threads"
            ),
            Tuning.DEFAULTS.map { it.key }
        )
    }
}
