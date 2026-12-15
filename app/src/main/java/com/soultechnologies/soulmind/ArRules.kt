package com.soultechnologies.soulmind

// Port of tiny-voca's arabic_frontend.py (Apache-2.0) for the Levantine voice.
data class Phone(val p: String, val word: Int, val stress: Int = 0, val optional: Boolean = false)
data class Letter(val ch: Char, val marks: MutableSet<Char>)

object ArRules {
    private val D = ArData
    private const val FATHA = '\u064E'; private const val DAMMA = '\u064F'; private const val KASRA = '\u0650'
    private const val SUKUN = '\u0652'; private const val SHADDA = '\u0651'; private const val FATHATAN = '\u064B'
    private const val DAMMATAN = '\u064C'; private const val KASRATAN = '\u064D'; private const val DAGGER = '\u0670'
    private val MARKS = setOf(FATHA, DAMMA, KASRA, SUKUN, SHADDA, FATHATAN, DAMMATAN, KASRATAN, DAGGER)
    private val SHORT = mapOf(FATHA to "a", DAMMA to "u", KASRA to "i")
    private val TANWEEN = mapOf(FATHATAN to "a", DAMMATAN to "u", KASRATAN to "i")
    private val PREFIX_KEYS = setOf('و','ف','ب','ل','ك')
    private val PUNCT_MAP = mapOf('،' to ",", ',' to ",", '.' to ".", '؟' to "?", '?' to "?", '!' to "!", '؛' to ";", ';' to ";", ':' to ":", '…' to "…")
    private const val DIALECT = true

    fun stripMarks(s: String): String = s.filter { it !in MARKS }

    fun letters(word: String): MutableList<Letter> {
        val out = ArrayList<Letter>()
        for (ch in word) {
            if (ch in MARKS) { if (out.isNotEmpty()) out[out.size - 1].marks.add(ch) }
            else if ((ch in '\u0621'..'\u064A') || ch == '\u0671') out.add(Letter(ch, HashSet()))
        }
        return out
    }

    private val SA_TOKEN = Regex("dʒ|sˤ|dˤ|tˤ|ðˤ|zˤ|lˤ|eː|oː|aː|iː|uː|ɑː|[abdfhijklmnqrstuwxzɡʔʕħθðʃʒɣɑeoə]")

    fun saudiLexicon(bare: String, firstInPhrase: Boolean): List<String>? {
        fun lex(w: String, first: Boolean): List<String>? {
            val v = D.LEVANT_LEXICON[w] ?: return null
            var seq = SA_TOKEN.findAll(v).map { it.value }.toMutableList()
            if (seq.firstOrNull() == "ə") seq = if (first) mutableListOf("ʔ", "e").also { it.addAll(seq.drop(1)) } else seq.drop(1).toMutableList()
            return seq
        }
        lex(bare, firstInPhrase)?.let { return it }
        for ((pre, ph) in listOf("ال" to emptyList(), "بال" to listOf("b", "e"), "وال" to listOf("w", "e"),
                                 "فال" to listOf("f", "e"), "عال" to listOf("ʕ", "a"), "كال" to listOf("k", "e"))) {
            if (bare.startsWith(pre) && bare.length > pre.length + 1 && D.LEVANT_LEXICON.containsKey(bare.substring(pre.length))) {
                val rest = lex(bare.substring(pre.length), false) ?: continue
                val c = bare[pre.length]
                val art = if (c in D.SUN) listOf(D.CONS[c.toString()] ?: "l") else listOf("l")
                val head = if (ph.isNotEmpty()) ph else if (firstInPhrase) listOf("ʔ", "e") else listOf("e")
                return head + art + rest
            }
        }
        if (bare.length > 2 && bare[0] in PREFIX_KEYS) {
            val rest = lex(bare.substring(1), false)
            if (rest != null) return listOf(D.CONS[bare[0].toString()] ?: "") .filter { it.isNotEmpty() } + rest
        }
        return null
    }

    fun wordPhones(wordIn: String, firstInPhrase: Boolean, lastInPhraseIn: Boolean): Pair<List<Phone>, Boolean> {
        var lastInPhrase = lastInPhraseIn
        val bare = stripMarks(wordIn)
        saudiLexicon(bare, firstInPhrase)?.let { seq -> return Pair(seq.map { Phone(it, -1) }, false) }
        D.LEXICON[bare]?.let { lexv ->
            var seq = Regex("dʒ|sˤ|dˤ|tˤ|ðˤ|zˤ|lˤ|[a-zʔʕħθðʃʒɣχ]ː?").findAll(lexv).map { it.value }.toMutableList()
            if (bare.startsWith("ال") && !firstInPhrase) seq = seq.drop(2).toMutableList()
            if (!lastInPhrase && lexv.last() in "aiu" && seq.size > 1)
                return Pair(seq.mapIndexed { i, s -> Phone(s, -1, 0, i == seq.size - 1) }, bare.startsWith("ال"))
            return Pair(seq.map { Phone(it, -1) }, bare.startsWith("ال"))
        }
        val L = letters(wordIn)
        if (L.isEmpty()) return Pair(emptyList(), false)
        fun has(i: Int, m: Char) = L[i].marks.contains(m)
        fun anyShort(i: Int) = L[i].marks.any { it in SHORT.keys }
        if (L.size > 2 && L[L.size - 1].ch == 'ك' && (has(L.size - 1, FATHA) || has(L.size - 1, KASRA)) &&
            L[L.size - 2].ch !in "اويى") {
            val v = if (has(L.size - 1, FATHA)) FATHA else KASRA
            val li = L.size - 2; val ki = L.size - 1
            L[li].marks.removeAll(SHORT.keys); L[li].marks.removeAll(TANWEEN.keys); L[li].marks.remove(SUKUN)
            L[li].marks.add(v)
            L[ki].marks.remove(FATHA); L[ki].marks.remove(KASRA); L[ki].marks.add(SUKUN)
        }
        if (L.size > 2 && L[L.size - 1].ch == 'ك' && !(anyShort(L.size - 1) || L[L.size - 1].marks.any { it in TANWEEN.keys } ||
                has(L.size - 1, SUKUN) || has(L.size - 1, SHADDA)) && has(L.size - 2, DAMMA) && L[L.size - 2].ch !in "اويى") {
            val i2 = L.size - 2; val i1 = L.size - 1
            L[i2].marks.remove(DAMMA); L[i2].marks.add(FATHA)
            L[i1].marks.clear(); L[i1].marks.add(SUKUN)
        }
        if (L.size > 4 && L[L.size - 1].ch in "اموهن" &&
            (L[L.size - 2].ch to L[L.size - 1].ch) in setOf('ه' to 'ا', 'ه' to 'م', 'ك' to 'م', 'ن' to 'ا', 'ه' to 'ن') &&
            L[L.size - 3].ch !in "اويى" && anyShort(L.size - 3) && !has(L.size - 3, SUKUN)) {
            val i3 = L.size - 3
            L[i3].marks.removeAll(SHORT.keys); L[i3].marks.add(SUKUN)
        }
        var fathatanN = false
        run {
            var k = if (L[L.size - 1].ch in "اى" && L.size > 1) L.size - 2 else L.size - 1
            if (has(k, FATHATAN) && L[k].ch != 'ة') {
                L[k].marks.remove(FATHATAN); L[k].marks.add(SUKUN); fathatanN = true
                if (k == L.size - 2) L.removeAt(L.size - 1)
            }
        }
        lastInPhrase = true
        val qAsHamza = bare !in D.LEVANT_Q_WORDS &&
            !(bare.isNotEmpty() && bare[0] in "وفبل" && bare.substring(1) in D.LEVANT_Q_WORDS)
        if (L.size > 2 && L[L.size - 1].ch == 'ه' && L[L.size - 2].ch !in "اويى" &&
            (has(L.size - 1, DAMMA) || has(L.size - 2, DAMMA) || has(L.size - 2, FATHA) || has(L.size - 2, KASRA)) &&
            !has(L.size - 2, SUKUN) && !has(L.size - 1, SHADDA)) {
            val i2 = L.size - 2
            L[i2].marks.removeAll(SHORT.keys); L[i2].marks.removeAll(TANWEEN.keys); L[i2].marks.add(SUKUN)
            L[L.size - 1] = Letter('\u0000', HashSet())
        }
        val out = ArrayList<Phone>()
        var wasl = false
        var i = 0
        var artL = false
        if (i == 0 && L.size > 2 && L[0].ch in "وفبك" && L[1].ch == 'ا' && L[2].ch == 'ل') {
            val c = L[0]
            val v = c.marks.firstOrNull { it in SHORT.keys }?.let { SHORT[it] } ?: if (c.ch != 'ب') "a" else "i"
            out.add(Phone(D.CONS[c.ch.toString()] ?: "", -1)); out.add(Phone(v, -1))
            i = 1
        }
        if (i == 0 && L.size > 2 && L[0].ch == 'ل' && L[1].ch == 'ل' && !has(0, SUKUN)) {
            out.add(Phone("l", -1)); out.add(Phone("i", -1)); i = 1; artL = true
        }
        if (!artL && i < L.size - 1 && L[i].ch in "اٱ" && L[i + 1].ch == 'ل') {
            val nxt = if (i + 2 < L.size) L[i + 2].ch else ' '
            wasl = true
            if (firstInPhrase) { out.add(Phone("ʔ", -1)); out.add(Phone("a", -1)) }
            i += 1
            if (nxt in D.SUN) {
                i += 1
                if (L[i].ch != 'ل' && !has(i, SHADDA)) L[i].marks.add(SHADDA)
            } else { out.add(Phone("l", -1)); i += 1 }
        } else if (artL) {
            i = 1
            val nxt = if (L.size > 2) L[2].ch else ' '
            if (nxt in D.SUN && nxt != 'ل') {
                i = 2
                if (!has(2, SHADDA)) L[2].marks.add(SHADDA)
            } else { out.add(Phone("l", -1)); i = 2 }
        } else if (i == 0 && L[0].ch in "اٱ") {
            wasl = true
            val v = L[0].marks.firstOrNull { it in SHORT.keys }?.let { SHORT[it] } ?: "i"
            if (firstInPhrase) { out.add(Phone("ʔ", -1)); out.add(Phone(v, -1)) }
            i = 1
        }
        val n = L.size
        while (i < n) {
            val c = L[i].ch
            val m = L[i].marks
            val last = i == n - 1
            val nxt = if (i + 1 < n) L[i + 1] else null
            val prevV = if (out.isNotEmpty()) out[out.size - 1].p else ""
            when {
                c == 'ا' -> {
                    when {
                        prevV == "a" || prevV == "ɑ" -> out[out.size - 1] = Phone("aː", -1)
                        last && n > 1 && L[i - 1].ch == 'و' -> {}
                        i > 0 && has(i - 1, FATHATAN) -> {}
                        else -> out.add(Phone("aː", -1))
                    }
                    i += 1
                }
                c == 'آ' -> { out.add(Phone("ʔ", -1)); out.add(Phone("aː", -1)); i += 1 }
                c == 'ى' -> {
                    if (prevV == "a" || prevV == "ɑ" || prevV.isEmpty()) {
                        if (out.isNotEmpty()) out[out.size - 1] = Phone("aː", -1) else out.add(Phone("aː", -1))
                    } else if (prevV == "i") out[out.size - 1] = Phone("iː", -1)
                    else out.add(Phone("aː", -1))
                    i += 1
                }
                (c == 'و' || c == 'ي') && !(anyShort(i) || m.any { it in TANWEEN.keys } || m.contains(SHADDA)) -> {
                    val longv = if (c == 'و') "u" to "uː" else "i" to "iː"
                    if (prevV == longv.first) { out[out.size - 1] = Phone(longv.second, -1); i += 1 }
                    else if ((prevV == "a" || prevV == "ɑ") && m.contains(SUKUN)) {
                        out[out.size - 1] = Phone(if (c == 'ي') "eː" else "oː", -1); i += 1
                    } else if (prevV.isEmpty() || prevV in D.VOWELS) {
                        if (!m.contains(SUKUN) && m.isEmpty() && prevV !in D.VOWELS) { out.add(Phone(longv.second, -1)); i += 1 }
                        else { out.add(Phone(D.CONS[c.toString()] ?: "", -1)); i += 1 }
                    } else { out.add(Phone(D.CONS[c.toString()] ?: "", -1)); i += 1 }
                }
                c == '\u0000' -> { out.add(Phone("o", -1)); i += 1 }
                c == 'ة' -> {
                    if (lastInPhrase) {
                        if (out.isNotEmpty() && (out[out.size - 1].p == "a" || out[out.size - 1].p == "ɑ") &&
                            out.size > 1 && out[out.size - 2].p !in D.GUTTURAL_A) out[out.size - 1] = Phone("e", -1)
                        i += 1
                    } else {
                        out.add(Phone("t", -1))
                        // fall through to the shared vowel handling below
                        val tv = m.firstOrNull { it in TANWEEN.keys }
                        val sv = m.firstOrNull { it in SHORT.keys }
                        if (tv != null) {
                            val v = TANWEEN[tv]!!
                            if (lastInPhrase) { if (v == "a" && c != 'ة') out.add(Phone("aː", -1)) }
                            else { out.add(Phone(v, -1, 0, true)); out.add(Phone("n", -1, 0, true)) }
                        } else if (sv != null) {
                            val v = SHORT[sv]!!
                            if (!(last && lastInPhrase)) out.add(Phone(v, -1, 0, last))
                        }
                        i += 1
                    }
                }
                else -> {
                    val cons: String? = when {
                        c == 'ق' && qAsHamza -> "ʔ"
                        c == 'ج' -> "ʒ"
                        c in "ثذظ" -> mapOf('ث' to "s", 'ذ' to "z", 'ظ' to "zˤ")[c]
                        else -> D.CONS[c.toString()]
                    }
                    if (cons == null) { i += 1 }
                    else {
                        out.add(Phone(cons, -1))
                        if ((c == 'أ' || c == 'إ') && !(anyShort(i) || m.any { it in TANWEEN.keys } || m.contains(SUKUN)) &&
                            nxt != null && nxt.ch !in "اوي") m.add(if (c == 'إ') KASRA else FATHA)
                        if (m.contains(SHADDA)) out.add(Phone(cons, -1))
                        if (m.contains(DAGGER)) out.add(Phone("aː", -1))
                        val tv = m.firstOrNull { it in TANWEEN.keys }
                        val sv = m.firstOrNull { it in SHORT.keys }
                        if (tv != null) {
                            val v = TANWEEN[tv]!!
                            if (lastInPhrase) { if (v == "a" && c != 'ة') out.add(Phone("aː", -1)) }
                            else { out.add(Phone(v, -1, 0, true)); out.add(Phone("n", -1, 0, true)) }
                        } else if (sv != null) {
                            val v = SHORT[sv]!!
                            if (!(last && lastInPhrase)) out.add(Phone(v, -1, 0, last))
                        }
                        i += 1
                    }
                }
            }
        }
        if (fathatanN) { out.add(Phone("a", -1)); out.add(Phone("n", -1)) }
        return Pair(out, wasl)
    }

    fun emphasis(seq: List<String>): List<String> {
        val out = seq.toMutableList()
        for (k in out.indices) {
            val p = out[k]
            if (p != "a" && p != "aː") continue
            val prev = if (k > 0) out[k - 1] else ""
            val nxt = if (k + 1 < out.size) out[k + 1] else ""
            if (prev in D.EMPHATIC || prev in D.BACKING_BEFORE || nxt in D.EMPHATIC) out[k] = if (p == "a") "ɑ" else "ɑː"
        }
        return out
    }

    fun syllableStress(phones: List<String>): Int? {
        val vidx = phones.indices.filter { phones[it] in D.VOWELS }
        if (vidx.isEmpty()) return null
        val syl = ArrayList<Pair<Int, Int>>()
        for ((j, k) in vidx.withIndex()) {
            var coda = if (j + 1 < vidx.size) (vidx[j + 1] - k - 2) else (phones.size - k - 1)
            if (coda < 0) coda = 0
            val w = if (phones[k] !in D.LONG && coda == 0) 1
                    else if ((if (phones[k] in D.LONG) 1 else 0) + coda == 1) 2 else 3
            syl.add(k to w)
        }
        if (syl.size == 1) return syl[0].first
        if (syl[syl.size - 1].second == 3) return syl[syl.size - 1].first
        if (syl[syl.size - 2].second >= 2 || syl.size == 2) return syl[syl.size - 2].first
        return syl[syl.size - 3].first
    }


    fun normalize(text: String): String {
        var t = text.replace('\u2019', '\'').replace('\u2018', '\'')
        t = t.replace(Regex("(?<![\u0621-\u064A])([وف]?[بكلف])\u0640\\s*(?=[\u0621-\u064A])"), "$1")
        t = t.replace(Regex("\\u0640(?!\\s*[A-Za-z\\u00C0-\\u00FF0-9])"), "")
        t = ArNumbers.expand(t)
        t = t.replace(Regex("[\"«»“”()\\[\\]{}<>*_~`|/\\\\]"), " ")
        t = t.replace(Regex("\\s*-\\s*"), " ")
        t = t.replace(Regex("\u0640\\s*"), "\u0640 ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    fun splitPhrases(text: String): List<Pair<String, String>> {
        val t = normalize(text)
        val out = ArrayList<Pair<String, String>>()
        val sb = StringBuilder()
        var punct = StringBuilder()
        for (ch in t) {
            if (ch in ArData.PAUSE_PUNCT) { punct.append(ch) }
            else {
                if (punct.isNotEmpty()) {
                    val ph = sb.toString().trim()
                    if (ph.isNotEmpty()) out.add(Pair(ph, punct.toString()))
                    sb.setLength(0); punct.setLength(0)
                }
                sb.append(ch)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(Pair(tail, punct.toString()))
        else if (punct.isNotEmpty() && out.isNotEmpty()) out[out.size - 1] = Pair(out[out.size - 1].first, punct.toString())
        return out
    }

    /** diacritized phrases + their punctuation -> symbol strings (no <bos>/<eos>) */
    fun phonemize(diacritized: List<String>, puncts: List<String>): List<String> =
        phonemizePhones(diacritized, puncts).map { it.p }

    fun phonemizePhones(diacritized: List<String>, puncts: List<String>): List<Phone> {
        val res = ArrayList<Phone>()
        var wi = 0
        for ((idx, dphrase) in diacritized.withIndex()) {
            val words = dphrase.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val pw = ArrayList<Pair<List<Phone>, Boolean>>()
            for ((j, w) in words.withIndex()) pw.add(wordPhones(w, j == 0, j == words.size - 1))
            for (j in 1 until pw.size) {
                if (pw[j].second && pw[j - 1].first.isNotEmpty()) {
                    val prev = pw[j - 1].first.toMutableList()
                    val lastP = prev.last().p
                    if (lastP in D.LONG) {
                        val short = mapOf("aː" to "a", "iː" to "i", "uː" to "u", "ɑː" to "ɑ")[lastP] ?: lastP
                        prev[prev.size - 1] = Phone(short, -1)
                        pw[j - 1] = Pair(prev, pw[j - 1].second)
                    } else if (lastP !in D.VOWELS) {
                        val helper = if (stripMarks(words[j - 1]) in setOf("هم", "أنتم", "لكم", "عليهم", "بكم", "منهم")) "u"
                                     else if (stripMarks(words[j - 1]) == "من") "a" else "i"
                        prev.add(Phone(helper, -1))
                        pw[j - 1] = Pair(prev, pw[j - 1].second)
                    } else if (prev.last().optional) {
                        prev[prev.size - 1] = Phone(lastP, -1)
                        pw[j - 1] = Pair(prev, pw[j - 1].second)
                    }
                }
            }
            for (j in 1 until pw.size) {
                if (stripMarks(words[j]) == "الله" && pw[j - 1].first.isNotEmpty() && pw[j - 1].first.last().p == "i") {
                    pw[j] = Pair(pw[j].first.map { if (it.p == "lˤ") Phone("l", -1) else it }, pw[j].second)
                }
            }
            for ((j, pair) in pw.withIndex()) {
                val seq = pair.first
                if (seq.isEmpty()) continue
                val ps = emphasis(seq.map { it.p })
                val st = syllableStress(ps)
                if (j > 0) res.add(Phone("<sp>", -1))
                for (k in ps.indices) {
                    res.add(Phone(ps[k], wi, if (k == st) 1 else 0, seq[k].optional))
                }
                wi += 1
            }
            val punct = puncts.getOrNull(idx) ?: ""
            res.add(Phone(if (punct.isNotEmpty()) PUNCT_MAP[punct[0]] ?: "," else "<sp>", -1))
        }
        if (res.isNotEmpty() && res.last().p == "<sp>") res.removeAt(res.size - 1)
        return res
    }
}
