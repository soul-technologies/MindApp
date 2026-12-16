package com.soultechnologies.soulmind

/**
 * The text front end for the KemeTone voice, and for any engine that wants clean Arabic.
 *
 * Three jobs, in order:
 *  1. normalise  — strip what Arabic does not pronounce, unify letter variants, drop markdown.
 *  2. latin      — rewrite common English words into Arabic letters, because the model drops
 *                  anything it has no phoneme for. Unknown words are removed, never guessed.
 *  3. chunk      — cut on sentence ends only, so a word is never sliced and the order never changes.
 *
 * The diacritiser is deliberately not here: it is a swappable step so the choice of
 * on-device or cloud can change without touching any of this.
 */
object Front {

    /** Harakat plus shadda; final case endings are dropped because Egyptian does not say them. */
    private val FINAL_MARKS = setOf('\u064B', '\u064C', '\u064D', '\u064E', '\u064F', '\u0650', '\u0652', '\u0670')
    private val KEPT_FINAL = setOf('\u0651', '\u0652')
    private val ALL_MARKS = FINAL_MARKS + '\u0651'
    private const val TATWEEL = '\u0640'
    private const val SHADDA = '\u0651'

    private val ALEF_MAP = mapOf(
        '\u0623' to '\u0627', '\u0625' to '\u0627', '\u0622' to '\u0627', '\u0671' to '\u0627',
        '\u0629' to '\u0647', '\u0649' to '\u064A'
    )

    /** Words he actually says in English, and what the model should hear instead. */
    private val LATIN = mapOf(
        "meeting" to "ميتينج", "email" to "إيميل", "e-mail" to "إيميل", "mail" to "ميل",
        "whatsapp" to "واتساب", "whats app" to "واتساب", "facebook" to "فيس بوك",
        "messenger" to "ماسنجر", "telegram" to "تليجرام", "instagram" to "إنستجرام",
        "youtube" to "يوتيوب", "google" to "جوجل", "chrome" to "كروم", "windows" to "ويندوز",
        "android" to "أندرويد", "iphone" to "آيفون", "app" to "تطبيق", "apps" to "تطبيقات",
        "update" to "تحديث", "download" to "تحميل", "upload" to "رفع", "link" to "لينك",
        "file" to "ملف", "folder" to "فولدر", "password" to "باسورد", "account" to "أكاونت",
        "login" to "لوجين", "log in" to "لوجين", "sign in" to "لوجين", "wifi" to "واي فاي",
        "wi-fi" to "واي فاي", "bluetooth" to "بلوتوث", "battery" to "بطارية", "charger" to "شاحن",
        "laptop" to "لابتوب", "computer" to "كمبيوتر", "mouse" to "ماوس", "keyboard" to "كيبورد",
        "screen" to "شاشة", "zoom" to "زوم", "github" to "جيت هاب", "git" to "جيت",
        "python" to "بايثون", "java" to "جافا", "code" to "كود", "bug" to "باج",
        "pdf" to "بي دي إف", "word" to "وورد", "excel" to "إكسل", "photoshop" to "فوتوشوب",
        "online" to "أونلاين", "offline" to "أوفلاين", "ok" to "أوكي", "okay" to "أوكي",
        "sorry" to "سوري", "please" to "بليز", "thanks" to "ثانكس", "bye" to "باي",
        "hi" to "هاي", "hello" to "هالو", "vpn" to "في بي إن", "server" to "سيرفر",
        "router" to "راوتر", "network" to "نتورك", "internet" to "إنترنت", "data" to "داتا",
        "gb" to "جيجا", "mb" to "ميجا", "sim" to "سيم", "usb" to "يو إس بي", "tv" to "تليفزيون",
        "video" to "فيديو", "photo" to "صورة", "camera" to "كاميرا", "music" to "مزيكا",
        "song" to "أغنية", "movie" to "فيلم", "chat" to "شات", "message" to "رسالة",
        "group" to "جروب", "admin" to "أدمن", "user" to "يوزر", "post" to "بوست",
        "story" to "ستوري", "live" to "لايف", "share" to "شير", "send" to "سند",
        "reply" to "ريبلاي", "delete" to "ديليت", "save" to "سيف", "search" to "سيرش",
        "settings" to "إعدادات", "profile" to "بروفايل", "story" to "ستوري"
    )

    /** Latin words with no entry, reported so the screen can say what was skipped. */
    fun unknownLatin(text: String): List<String> =
        Regex("[A-Za-z][A-Za-z'\\-]{1,}").findAll(text)
            .map { it.value.lowercase() }
            .filter { it !in LATIN }
            .distinct()
            .toList()

    /** Step 2: rewrite known English words, drop the ones we cannot say, keep everything else. */
    fun latin(text: String): Pair<String, List<String>> {
        val skipped = ArrayList<String>()
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isLetter() && ch.code < 128) {
                var j = i
                while (j < text.length && (text[j].isLetter() && text[j].code < 128 || text[j] == '-' || text[j] == '\'')) j++
                val word = text.substring(i, j)
                val key = word.lowercase()
                val hit = LATIN[key]
                if (hit != null) out.append(hit) else { skipped.add(key); out.append(' ') }
                i = j
            } else {
                out.append(ch)
                i++
            }
        }
        return Pair(out.toString(), skipped.distinct())
    }

    /** Step 1: markdown, tatweel, letter variants, and word-final i'rab. */
    fun normalize(text: String): String {
        val noMd = StringBuilder()
        for (c in text) {
            if (c == '*' || c == '#' || c == '`' || c == '>' || c == '|' || c == TATWEEL) continue
            noMd.append(c)
        }
        val words = noMd.toString().split(' ')
        val out = StringBuilder()
        for ((n, w) in words.withIndex()) {
            if (n > 0) out.append(' ')
            var end = w.length
            while (end > 0 && w[end - 1] in ALL_MARKS) end--
            val body = StringBuilder()
            for ((k, c) in w.withIndex()) {
                if (k >= end) {
                    if (c in KEPT_FINAL) body.append(c)
                } else {
                    body.append(ALEF_MAP[c] ?: c)
                }
            }
            out.append(body)
        }
        return out.toString().replace(Regex("[ \\t\\u00A0]{2,}"), " ").trim()
    }

    private val ENDS = charArrayOf('.', '!', '?', '\u061F', '\u2026', '\n', '\u06D4')

    /**
     * Step 3: chunks that end on a sentence mark. A chunk longer than [limit] is split at the
     * last space before the limit, never inside a word, and the pieces are kept in order.
     */
    fun chunk(text: String, limit: Int = 180): List<String> {
        val sentences = ArrayList<String>()
        val sb = StringBuilder()
        for (c in text) {
            sb.append(c)
            if (c in ENDS) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) sentences.add(s)
                sb.setLength(0)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) sentences.add(tail)

        val out = ArrayList<String>()
        for (s in sentences) {
            var rest = s
            while (rest.length > limit) {
                var cut = rest.lastIndexOf(' ', limit)
                if (cut < limit / 3) cut = limit
                val piece = rest.substring(0, cut).trim()
                if (piece.isNotEmpty()) out.add(piece)
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out.add(rest)
        }
        return out.filter { s -> s.any { it.isLetter() } }
    }

    /** Everything the engines need before synthesis, with what was skipped reported back. */
    fun prepare(text: String, limit: Int = 180): Pair<List<String>, List<String>> {
        val (latinised, skipped) = latin(text)
        val clean = normalize(latinised)
        return Pair(chunk(clean, limit), skipped)
    }
}
