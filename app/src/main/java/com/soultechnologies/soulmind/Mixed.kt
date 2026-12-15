package com.soultechnologies.soulmind

/** Splits a phrase into Arabic and English runs and phonemizes each with its own front end,
 *  mirroring tiny-voca's text.py (Apache-2.0). English words are looked up in EnLex. */
object Mixed {

    private val AR_LETTER = Regex("[\\u0621-\\u064A\\u0671]")
    private val LATIN_TOKEN = Regex("^[A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u00FF\\u0153\\u0152\\u00E6\\u00C6'0-9]+$")
    private val ARTICLE = Regex("^(?:(?<pre>[\\u0648\\u0641]?[\\u0628\\u0643]?)(?<al>\\u0627\\u0644|\\u0644\\u0644)\\u0640)$|^(?:(?<only>[\\u0648\\u0641]?[\\u0628\\u0643\\u0644])\\u0640)$")
    private val SUN_EN = setOf("t", "d", "s", "z", "n", "l", "ɹ", "ʁ", "ʃ", "ʒ", "θ", "ð")
    private val CONJ = mapOf("و" to listOf("w", "a"), "ف" to listOf("f", "a"))
    private val PREFIX = mapOf("و" to listOf("w", "a"), "ف" to listOf("f", "a"), "ب" to listOf("b", "i"),
                               "ك" to listOf("k", "a"), "ل" to listOf("l", "i"))

    data class Run(val kind: String, var text: String, var article: Pair<String, String>?)

    fun runs(phrase: String): List<Run> {
        val out = ArrayList<Run>()
        for (w in phrase.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val m = ARTICLE.find(w)
            if (m != null) {
                val pre = if (m.groups["al"] != null) (m.groups["pre"]?.value ?: "") else (m.groups["only"]?.value ?: "")
                val al = m.groups["al"]?.value ?: ""
                out.add(Run("art", "", Pair(pre, al)))
                continue
            }
            val kind = when {
                LATIN_TOKEN.matches(w) -> "en"
                AR_LETTER.containsMatchIn(w) -> "ar"
                else -> continue
            }
            val last = out.lastOrNull()
            if (last != null && last.kind == kind) {
                last.text = last.text + " " + w
            } else {
                var article: Pair<String, String>? = null
                if (out.isNotEmpty() && out.last().kind == "art") article = out.removeAt(out.size - 1).article
                var word = w
                if (article != null && kind != "en") {
                    word = article.first + article.second + word
                    article = null
                }
                out.add(Run(kind, word, article))
            }
        }
        return out.filter { it.kind != "art" }
    }

    private fun articlePhones(pre: String, al: String, firstPhone: String, phraseInitial: Boolean): List<Phone> {
        val ph = ArrayList<Phone>()
        for (ch in pre) for (p in PREFIX[ch.toString()] ?: emptyList()) ph.add(Phone(p, -1))
        when {
            al == "لل" -> { ph.add(Phone("l", -1)); ph.add(Phone("i", -1)) }
            al.isEmpty() -> return ph
            pre.isEmpty() -> if (phraseInitial) { ph.add(Phone("ʔ", -1, 0, true)); ph.add(Phone("a", -1)) }
                            else ph.add(Phone("a", -1, 0, true))
        }
        ph.add(Phone(if (firstPhone in SUN_EN) firstPhone else "l", -1))
        return ph
    }

    private fun englishWords(run: String): List<List<Phone>> {
        val out = ArrayList<List<Phone>>()
        for (w in run.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val clean = w.trim('\'', '"', ',', '.', '?', '!', ';', ':')
            val hit = EnLex.lookup(clean)
            if (hit != null) out.add(hit)
        }
        return out
    }

    /** One phrase -> phones, with <sp> between words and the article handled for English runs. */
    fun phrasePhones(phrase: String, catt: Catt): List<Phone> {
        val res = ArrayList<Phone>()
        var first = true
        for (run in runs(phrase)) {
            val words: List<List<Phone>> = if (run.kind == "ar") {
                val dia = catt.diacritize(run.text).trim()
                if (dia.isEmpty()) emptyList()
                else {
                    val ps = ArRules.phonemizePhones(listOf(dia), listOf(""))
                    // regroup into words on the <sp> separators
                    val groups = ArrayList<List<Phone>>()
                    var cur = ArrayList<Phone>()
                    for (p in ps) {
                        if (p.p == "<sp>") { if (cur.isNotEmpty()) { groups.add(cur); cur = ArrayList() } }
                        else cur.add(p)
                    }
                    if (cur.isNotEmpty()) groups.add(cur)
                    groups
                }
            } else englishWords(run.text)

            var list = words
            if (run.kind == "ar" && list.isNotEmpty()) {
                val firstWord = run.text.split(Regex("\\s+"))[0]
                CONJ[firstWord]?.let { c ->
                    list = listOf(c.map { Phone(it, -1) }) + list.drop(1)
                }
            }
            if (run.kind == "en" && list.isNotEmpty() && run.article != null) {
                val art = articlePhones(run.article!!.first, run.article!!.second, list[0][0].p, first)
                list = listOf(art + list[0]) + list.drop(1)
            }
            for (w in list) {
                if (w.isEmpty()) continue
                if (res.isNotEmpty()) res.add(Phone("<sp>", -1))
                res.addAll(w)
                first = false
            }
        }
        return res
    }

    /** Whole text -> phones with punctuation, ready for the voice model. */
    fun sentencePhones(text: String, catt: Catt): List<Phone> {
        val res = ArrayList<Phone>()
        for ((phrase, punct) in ArRules.splitPhrases(text)) {
            val ps = phrasePhones(phrase, catt)
            if (ps.isEmpty()) continue
            res.addAll(ps)
            res.add(Phone(punctSymbol(punct), -1))
        }
        if (res.isNotEmpty() && res.last().p == "<sp>") res.removeAt(res.size - 1)
        return res
    }

    private val PUNCT = mapOf('،' to ",", ',' to ",", '.' to ".", '؟' to "?", '?' to "?", '!' to "!",
                              '؛' to ";", ';' to ";", ':' to ":", '…' to "…")
    private fun punctSymbol(p: String): String = if (p.isEmpty()) "<sp>" else PUNCT[p[0]] ?: ","
}
