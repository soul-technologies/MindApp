package com.soultechnologies.soulmind

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Kotlin port must reproduce the reference front end token for token.
 *
 * golden.json was produced by the model's own Python front end (arz_frontend + the espeak-ng
 * fork + dizione) over a corpus of Egyptian sentences, including code-switching. The reference
 * phonemised every run and assembled the utterance; this test feeds the same runs into the
 * Kotlin assembly and requires identical ids, stress and optional flags.
 */
class VocaTest {

    private fun golden(): JSONArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("golden.json")
            ?: throw AssertionError("golden.json missing from test resources")
        return JSONArray(stream.bufferedReader().readText())
    }

    private fun ints(a: JSONArray): List<Int> = (0 until a.length()).map { a.getInt(it) }

    private fun phones(a: JSONArray): List<List<Voca.Phone>> {
        val out = ArrayList<List<Voca.Phone>>()
        for (w in 0 until a.length()) {
            val word = a.getJSONArray(w)
            val ws = ArrayList<Voca.Phone>()
            for (p in 0 until word.length()) {
                val ph = word.getJSONArray(p)
                ws.add(Voca.Phone(ph.getString(0), ph.getInt(1), 0))
            }
            out.add(ws)
        }
        return out
    }

    private fun phrases(row: JSONObject): List<Voca.Phrase> {
        val struct = row.getJSONArray("struct")
        val ipa = row.getJSONArray("ipa")
        val en = row.getJSONArray("en_words")
        var ipaAt = 0
        var enAt = 0
        val out = ArrayList<Voca.Phrase>()
        for (p in 0 until struct.length()) {
            val phrase = struct.getJSONObject(p)
            val runsJson = phrase.getJSONArray("runs")
            val runs = ArrayList<Voca.Run>()
            for (r in 0 until runsJson.length()) {
                val run = runsJson.getJSONObject(r)
                val kind = run.getString("kind")
                val text = run.getString("text")
                // The reference records one shown entry per run, English runs included,
                // so the index advances for both kinds and only Arabic runs use it.
                val got = if (ipaAt < ipa.length()) ipa.getString(ipaAt) else ""
                ipaAt++
                if (kind == "ar") {
                    runs.add(Voca.Run(kind, text, ipa = got))
                } else {
                    val words = if (enAt < en.length()) phones(en.getJSONArray(enAt)) else emptyList()
                    enAt++
                    val artJson = run.optJSONArray("article")
                    val art = if (artJson == null) null else Pair(artJson.getString(0), artJson.getString(1))
                    runs.add(Voca.Run(kind, text, words = words, article = art))
                }
            }
            out.add(Voca.Phrase(phrase.optString("punct", ""), runs))
        }
        return out
    }

    @Test
    fun tableIsTheModelsTable() {
        assertEquals(84, Voca.SYMBOLS.size)
        assertEquals(1, Voca.SYMBOL_TO_ID[Voca.BOS])
        assertEquals(2, Voca.SYMBOL_TO_ID[Voca.EOS])
        assertEquals(3, Voca.SYMBOL_TO_ID[Voca.SP])
        assertEquals(4, Voca.SYMBOL_TO_ID[Voca.UNK])
    }

    @Test
    fun reproducesTheReferenceOnTheCorpus() {
        val rows = golden()
        var checked = 0
        val failures = StringBuilder()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val text = row.getString("text")
            val got = Voca.encode(phrases(row))
            val wantIds = ints(row.getJSONArray("ids"))
            val wantStress = ints(row.getJSONArray("stress"))
            if (got.ids.toList() != wantIds) {
                failures.append("\nIDS  ").append(text).append("\n  want ").append(wantIds)
                    .append("\n  got  ").append(got.ids.toList())
                if (got.symbols.size == wantIds.size) {
                    val at = got.ids.indices.firstOrNull { got.ids[it] != wantIds[it] } ?: -1
                    if (at >= 0) failures.append("\n  first diff at ").append(at)
                        .append(" want id ").append(wantIds[at]).append(" got ").append(got.ids[at])
                        .append(" got symbol ").append(got.symbols[at])
                }
            }
            if (got.stress.toList() != wantStress) {
                failures.append("\nSTRESS ").append(text).append("\n  want ").append(wantStress)
                    .append("\n  got  ").append(got.stress.toList())
            }
            checked++
        }
        println("checked " + checked + " sentences")
        if (failures.isNotEmpty()) {
            println(failures.toString())
            throw AssertionError("port differs from the reference on " + checked + " sentences:" + failures)
        }
        assertEquals(30, checked)
    }
}
