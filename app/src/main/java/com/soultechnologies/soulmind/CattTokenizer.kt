package com.soultechnologies.soulmind

// Port of catt_tashkeel.tokenizer (Apache-2.0): letter/tashkeel pairing for the diacritizer.
object CattTokenizer {
    val LETTERS = listOf("<PAD>","<BOS>","<EOS>"," ","$","&","'","*","<",">","A","D","E","H","S","T","Y","Z",
        "b","d","f","g","h","j","k","l","m","n","p","q","r","s","t","v","w","x","y","z","|","}","<MASK>")
    val TASHKEEL = listOf("<PAD>","<BOS>","<EOS>","<NT>","<SD>","<SDD>","<SF>","<SFF>","<SK>","<SKK>",
        "F","K","N","a","i","o","u","~")
    val LETTER_IDS = LETTERS.withIndex().associate { it.value to it.index }
    val TASHKEEL_IDS = TASHKEEL.withIndex().associate { it.value to it.index }
    const val NT = "<NT>"
    val INVERSE_TAGS = mapOf("~a" to "<SF>", "~u" to "<SD>", "~i" to "<SK>", "~F" to "<SFF>", "~N" to "<SDD>", "~K" to "<SKK>")
    val TAGS = INVERSE_TAGS.entries.associate { (k, v) -> v to k }
    private val SHADDA_LAST = listOf("a~","u~","i~","F~","N~","K~")
    private val SHADDA_FIRST = listOf("~a","~u","~i","~F","~N","~K")
    private val TASHKEEL_CHARS = listOf("F","N","K","a","u","i","~","o")
    private val KEEP = Regex("[^\\u0621-\\u063A\\u0640-\\u0652\\u0670\\u0671\\ufefb\\ufef7\\ufef5\\ufef9 ]")

    fun clean(text: String): String =
        text.replace("\u0640", "").replace('\u0671', '\u0627').replace(KEEP, " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    fun unifyShaddah(t: String): String {
        var s = t
        for (i in SHADDA_LAST.indices) s = s.replace(SHADDA_LAST[i], SHADDA_FIRST[i])
        return s
    }

    fun pairs(text: String): List<Pair<String, String>> {
        var t = clean(text)
        t = ArBw.ar2bw(t).replace("`", "")
        t = unifyShaddah(t)
        for (c in TASHKEEL_CHARS) t = t.replace(c + c, c)
        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < t.length) {
            val ch = t[i].toString()
            val nxt = if (i + 1 < t.length) t[i + 1].toString() else ""
            if (i < t.length - 1 && ch !in TASHKEEL && nxt in TASHKEEL) {
                if (nxt == "~") {
                    val n2 = if (i + 2 < t.length) t[i + 2].toString() else ""
                    out.add(Pair(ch, INVERSE_TAGS["~$n2"] ?: "~"))
                } else out.add(Pair(ch, nxt))
            } else if (ch !in TASHKEEL) out.add(Pair(ch, NT))
            i += 1
        }
        return listOf(Pair("<BOS>", "<BOS>")) + out + listOf(Pair("<EOS>", "<EOS>"))
    }

    fun encode(text: String): Pair<List<Int>, List<Int>> {
        val ps = pairs(text)
        return Pair(ps.map { LETTER_IDS[it.first] ?: 0 }, ps.map { TASHKEEL_IDS[it.second] ?: 0 })
    }

    fun combine(ps: List<Pair<String, String>>): String = buildString {
        for ((letter, tag) in ps) {
            append(letter)
            val t = TAGS[tag]
            if (t != null) append(t) else if (tag != NT) append(tag)
        }
    }

    fun decode(inputIds: List<Int>, targetIds: List<Int>): String {
        var letters = inputIds.map { LETTERS[it] }.filter { it != "<BOS>" && it != "<EOS>" && it != "<PAD>" }
        val tags = ArrayList<String>()
        for ((i, t) in targetIds.withIndex()) {
            var s = TASHKEEL[t]
            if (i != 0 && s == "<BOS>") s = NT else if (i != targetIds.size - 1 && s == "<EOS>") s = NT
            tags.add(s)
        }
        val tagsF = tags.filter { it != "<BOS>" && it != "<EOS>" && it != "<PAD>" }
        val n = minOf(letters.size, tagsF.size)
        val ps = (0 until n).map { Pair(letters[it], tagsF[it]) }
        return ArBw.bw2ar(combine(ps))
    }
}
