package com.soultechnologies.soulmind

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** English pronunciation lexicon (from dizione's CMUdict lexicon, Apache-2.0), one word per line:
 *  word<TAB>phones, a leading ' on a phone marks stress. */
object EnLex {
    private var map: HashMap<String, List<Phone>>? = null

    fun load(assets: AssetManager): Boolean {
        if (map != null) return true
        val m = HashMap<String, List<Phone>>(200000)
        try {
            val stream = try { assets.open("en_lex.txt") } catch (e: Exception) { assets.open("en_lex.txt.gz") }
            stream.use { raw ->
                val gz = try { GZIPInputStream(raw) } catch (e: Exception) { raw }
                gz.use { z ->
                    BufferedReader(InputStreamReader(z, Charsets.UTF_8)).use { r ->
                        var line = r.readLine()
                        while (line != null) {
                            val tab = line.indexOf('\t')
                            if (tab > 0) {
                                val w = line.substring(0, tab)
                                val ph = line.substring(tab + 1).split(' ').map { s ->
                                    if (s.startsWith("'") && s.length > 1) Phone(s.substring(1), -1, 1)
                                    else Phone(s, -1, 0)
                                }
                                m[w] = ph
                            }
                            line = r.readLine()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return false
        }
        map = m
        return true
    }

    fun loadFrom(file: java.io.File): Boolean {
        if (map != null) return true
        val m = HashMap<String, List<Phone>>(200000)
        try {
            val raw0 = file.inputStream()
            val gz = try { java.util.zip.GZIPInputStream(raw0) } catch (e: Exception) { raw0 }
            gz.use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { r ->
                    var line = r.readLine()
                    while (line != null) {
                        val tab = line.indexOf('\t')
                        if (tab > 0) {
                            val w = line.substring(0, tab)
                            m[w] = line.substring(tab + 1).split(' ').map { s ->
                                if (s.startsWith("'") && s.length > 1) Phone(s.substring(1), -1, 1) else Phone(s, -1, 0)
                            }
                        }
                        line = r.readLine()
                    }
                }
            }
        } catch (e: Exception) { return false }
        map = m
        return true
    }

    fun ready(): Boolean = map != null

    fun lookup(word: String): List<Phone>? = map?.get(word.lowercase())
}
