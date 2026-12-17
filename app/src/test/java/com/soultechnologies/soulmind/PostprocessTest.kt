package com.soultechnologies.soulmind

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Kotlin post-processing must reproduce the model's own front end word for word.
 *
 * words.json holds 400 Egyptian words: the raw IPA espeak's arz voice produced for each, and the
 * surface form the reference post-processing turned it into. Same input, same output, or the port
 * is wrong.
 */
class PostprocessTest {

    private fun rows(): JSONArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("words.json")
            ?: throw AssertionError("words.json missing from test resources")
        return JSONArray(stream.bufferedReader().readText())
    }

    @Test
    fun reproducesTheReferenceOnFourHundredWords() {
        val rows = rows()
        val failures = StringBuilder()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val raw = row.getString("raw")
            val want = row.getString("exp")
            val got = Postprocess.word(raw)
            if (got != want) {
                failures.append("\n").append(row.getString("w"))
                    .append(" raw ").append(raw)
                    .append("\n  want ").append(want)
                    .append("\n  got  ").append(got)
            }
        }
        println("checked " + rows.length() + " words")
        if (failures.isNotEmpty()) {
            println(failures.toString())
            throw AssertionError("post-processing differs from the reference:" + failures)
        }
        assertEquals(400, rows.length())
    }
}
