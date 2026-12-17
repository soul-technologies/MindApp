package com.soultechnologies.soulmind

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Store(root: File) {

    data class Msg(val role: String, val text: String, val quote: String? = null)

    class Conv(val id: String, var title: String, var date: Long) {
        val msgs = ArrayList<Msg>()
    }

    private val dir = File(root, "conversations").apply { mkdirs() }

    /** How many conversation files could not be read; shown once so nothing disappears silently. */
    @Volatile var badCount: Int = 0
        private set

    fun all(): List<Conv> {
        val out = ArrayList<Conv>()
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".json")) {
                try {
                    val o = JSONObject(f.readText())
                    val c = Conv(o.getString("id"), o.optString("title", "محادثة"), o.optLong("date", 0L))
                    val arr = o.optJSONArray("msgs") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val m = arr.getJSONObject(i)
                        c.msgs.add(Msg(m.optString("role"), m.optString("text"), m.optString("q", null)))
                    }
                    out.add(c)
                } catch (e: Exception) {
                    badCount++
                    // Kept aside instead of retried on every launch, and never deleted.
                    try { f.renameTo(File(dir, f.name + ".bad")) } catch (e2: Exception) { }
                }
            }
        }
        out.sortByDescending { it.date }
        return out
    }

    fun save(c: Conv) {
        val o = JSONObject()
        o.put("id", c.id)
        o.put("title", c.title)
        o.put("date", c.date)
        val arr = JSONArray()
        for (m in c.msgs) {
            val j = JSONObject()
            j.put("role", m.role)
            j.put("text", m.text)
            if (m.quote != null) j.put("q", m.quote)
            arr.put(j)
        }
        o.put("msgs", arr)
        // Written aside and renamed into place: a half-written file must never replace the only
        // copy of a conversation. A rename on the same filesystem is atomic.
        val target = File(dir, c.id + ".json")
        val tmp = File(dir, c.id + ".json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun delete(id: String) {
        File(dir, id + ".json").delete()
    }
}
