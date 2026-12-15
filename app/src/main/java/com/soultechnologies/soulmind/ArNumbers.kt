package com.soultechnologies.soulmind

// Port of tiny-voca numbers.py (Apache-2.0): digits read as Arabic words.
object ArNumbers {
    private val ONES = listOf("صفر","واحد","اثنان","ثلاثة","أربعة","خمسة","ستة","سبعة","ثمانية","تسعة")
    private val TEENS = listOf("عشرة","أحد عشر","اثنا عشر","ثلاثة عشر","أربعة عشر","خمسة عشر","ستة عشر","سبعة عشر","ثمانية عشر","تسعة عشر")
    private val TENS = listOf("","","عشرون","ثلاثون","أربعون","خمسون","ستون","سبعون","ثمانون","تسعون")
    private val HUNDREDS = listOf("","مائة","مئتان","ثلاثمائة","أربعمائة","خمسمائة","ستمائة","سبعمائة","ثمانمائة","تسعمائة")
    private data class Scale(val value: Long, val one: String, val two: String, val few: String)
    private val SCALES = listOf(Scale(1000000000L,"مليار","ملياران","مليارات"),
                                Scale(1000000L,"مليون","مليونان","ملايين"),
                                Scale(1000L,"ألف","ألفان","آلاف"))

    private fun below1000(n0: Long): String {
        val parts = ArrayList<String>()
        var n = n0
        val h = (n / 100).toInt(); n %= 100
        if (h > 0) parts.add(HUNDREDS[h])
        if (n > 0) {
            if (n < 10) parts.add(ONES[n.toInt()])
            else if (n < 20) parts.add(TEENS[(n - 10).toInt()])
            else { val t = (n / 10).toInt(); val o = (n % 10).toInt()
                   parts.add(if (o > 0) "${ONES[o]} و${TENS[t]}" else TENS[t]) }
        }
        return parts.joinToString(" و")
    }

    fun words(n0: Long): String {
        var n = n0
        if (n == 0L) return ONES[0]
        if (n >= 1000000000000L) return n.toString().map { ONES[it - '0'] }.joinToString(" ")
        val parts = ArrayList<String>()
        for (s in SCALES) {
            val k = n / s.value; n %= s.value
            if (k == 0L) continue
            parts.add(when {
                k == 1L -> s.one
                k == 2L -> s.two
                k <= 10L -> "${below1000(k)} ${s.few}"
                else -> "${below1000(k)} ${s.one}"
            })
        }
        if (n > 0) parts.add(below1000(n))
        return parts.joinToString(" و")
    }

    private const val INDIC = "٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹"
    private const val ASCII = "01234567890123456789"
    fun toAscii(text: String): String = buildString { for (c in text) { val i = INDIC.indexOf(c); append(if (i >= 0) ASCII[i] else c) } }

    private val NUM = Regex("(-?)(\\d{1,3}(?:[,٬]\\d{3})+|\\d+)(?:[.٫](\\d+))?(\\s*[%٪])?")

    fun expand(text: String): String {
        val t = toAscii(text)
        val out = StringBuilder()
        var last = 0
        for (m in NUM.findAll(t)) {
            out.append(t, last, m.range.first)
            val sign = m.groupValues[1]; val whole = m.groupValues[2]
            val frac = m.groupValues[3]; val pct = m.groupValues[4]
            var w = words(whole.replace(",", "").replace("٬", "").toLong())
            if (frac.isNotEmpty()) w += " فاصلة " + (if (!frac.startsWith("0")) words(frac.toLong())
                                                      else frac.map { ONES[it - '0'] }.joinToString(" "))
            if (sign.isNotEmpty()) w = "سالب $w"
            if (pct.isNotEmpty()) w += " في المائة"
            out.append(" ").append(w).append(" ")
            last = m.range.last + 1
        }
        out.append(t, last, t.length)
        return out.toString().replace(Regex("[ \t]+"), " ").trim()
    }
}
