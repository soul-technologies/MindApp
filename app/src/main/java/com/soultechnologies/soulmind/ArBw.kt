package com.soultechnologies.soulmind
// Generated from catt_tashkeel.bw2ar (Apache-2.0).
object ArBw {
    val BUCK2UNI = mapOf("'" to "\u0621", "|" to "\u0622", ">" to "\u0623", "&" to "\u0624", "<" to "\u0625", "}" to "\u0626", "A" to "\u0627", "b" to "\u0628", "p" to "\u0629", "t" to "\u062a", "v" to "\u062b", "j" to "\u062c", "H" to "\u062d", "x" to "\u062e", "d" to "\u062f", "*" to "\u0630", "r" to "\u0631", "z" to "\u0632", "s" to "\u0633", "$" to "\u0634", "S" to "\u0635", "D" to "\u0636", "T" to "\u0637", "Z" to "\u0638", "E" to "\u0639", "g" to "\u063a", "_" to "\u0640", "f" to "\u0641", "q" to "\u0642", "k" to "\u0643", "l" to "\u0644", "m" to "\u0645", "n" to "\u0646", "h" to "\u0647", "w" to "\u0648", "Y" to "\u0649", "y" to "\u064a", "F" to "\u064b", "N" to "\u064c", "K" to "\u064d", "a" to "\u064e", "u" to "\u064f", "i" to "\u0650", "~" to "\u0651", "o" to "\u0652", "`" to "\u0670", "{" to "\u0671")
    val UNI2BUCK = BUCK2UNI.entries.associate { (k, v) -> v to k }
    fun ar2bw(s: String): String = buildString { for (c in s) append(UNI2BUCK[c.toString()] ?: c) }
    fun bw2ar(s: String): String = buildString { for (c in s) append(BUCK2UNI[c.toString()] ?: c) }
}
