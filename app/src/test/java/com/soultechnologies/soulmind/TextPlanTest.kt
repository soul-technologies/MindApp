package com.soultechnologies.soulmind

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Text splitting must match the reference front end: the same phrases, the same pause mark on each,
 * and the same Arabic/English runs with the same article attached to an English word.
 */
class TextPlanTest {

    private fun golden(): JSONArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("golden.json")
            ?: throw AssertionError("golden.json missing from test resources")
        return JSONArray(stream.bufferedReader().readText())
    }

    @Test
    fun splitsAndRunsMatchTheReference() {
        val rows = golden()
        val failures = StringBuilder()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val text = row.getString("text")
            val struct = row.getJSONArray("struct")

            val wantPhrases = ArrayList<Pair<String, String>>()
            val wantRuns = ArrayList<List<Triple<String, String, String>>>()
            for (p in 0 until struct.length()) {
                val phrase = struct.getJSONObject(p)
                wantPhrases.add(Pair(phrase.getString("text"), phrase.optString("punct", "")))
                val rs = phrase.getJSONArray("runs")
                val list = ArrayList<Triple<String, String, String>>()
                for (r in 0 until rs.length()) {
                    val run = rs.getJSONObject(r)
                    val art = run.optJSONArray("article")
                    val artText = if (art == null) "" else art.getString(0) + "|" + art.getString(1)
                    list.add(Triple(run.getString("kind"), run.getString("text"), artText))
                }
                wantRuns.add(list)
            }

            val gotPhrases = TextPlan.splitPhrases(text)
            if (gotPhrases.size != wantPhrases.size) {
                failures.append("\nPHRASE COUNT ").append(text)
                    .append("\n  want ").append(wantPhrases.map { it.first })
                    .append("\n  got  ").append(gotPhrases.map { it.text })
                continue
            }
            for (k in gotPhrases.indices) {
                if (gotPhrases[k].text != wantPhrases[k].first || gotPhrases[k].punct != wantPhrases[k].second) {
                    failures.append("\nPHRASE ").append(text)
                        .append("\n  want ").append(wantPhrases[k])
                        .append("\n  got  ").append(Pair(gotPhrases[k].text, gotPhrases[k].punct))
                }
                val gotRuns = TextPlan.runs(gotPhrases[k].text)
                    .map { Triple(it.kind, it.text, it.article?.let { a -> a.first + "|" + a.second } ?: "") }
                if (gotRuns != wantRuns[k]) {
                    failures.append("\nRUNS ").append(gotPhrases[k].text)
                        .append("\n  want ").append(wantRuns[k])
                        .append("\n  got  ").append(gotRuns)
                }
            }
        }
        println("checked " + rows.length() + " sentences for phrases and runs")
        if (failures.isNotEmpty()) {
            println(failures.toString())
            throw AssertionError("text plan differs from the reference:" + failures)
        }
    }
}
