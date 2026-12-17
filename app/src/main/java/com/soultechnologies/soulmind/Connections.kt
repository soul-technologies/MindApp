package com.soultechnologies.soulmind

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A connection is a service he adds himself: a name, how the key travels, the address, and the key.
 * The key lives in the encrypted store and is never written anywhere else; everything else is a
 * plain preference. Nothing here sends a request until something calls it, and a request the model
 * wants to make always passes the approval card first.
 */
class Connections(private val ctx: Context) {

    /** bearer = Authorization: Bearer <key>, header = a header he names, query = a parameter he names. */
    data class Conn(
        val id: String,
        val name: String,
        val kind: String,
        val baseUrl: String,
        val keyName: String
    )

    data class Res(val code: Int, val body: String, val error: String?)

    private val prefs get() = ctx.getSharedPreferences("conn2", Context.MODE_PRIVATE)

    fun list(): List<Conn> {
        seed()
        val out = ArrayList<Conn>()
        try {
            val a = JSONArray(prefs.getString("list", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(
                    Conn(
                        o.getString("id"), o.getString("name"), o.optString("kind", "bearer"),
                        o.getString("baseUrl"), o.optString("keyName", "")
                    )
                )
            }
        } catch (e: Exception) { }
        return out
    }

    fun byId(id: String): Conn? = list().firstOrNull { it.id == id }

    fun add(c: Conn) {
        val all = list().filter { it.id != c.id } + c
        val a = JSONArray()
        for (x in all) a.put(enc(x))
        prefs.edit().putString("list", a.toString()).apply()
    }

    fun remove(id: String) {
        val all = list().filter { it.id != id }
        val a = JSONArray()
        for (x in all) a.put(enc(x))
        prefs.edit().putString("list", a.toString()).apply()
        prefs.edit().remove(id + "_last").apply()
    }

    private fun enc(c: Conn): JSONObject = JSONObject()
        .put("id", c.id).put("name", c.name).put("kind", c.kind)
        .put("baseUrl", c.baseUrl).put("keyName", c.keyName)

    /** What the last real test said, so the row can show it after a restart. */
    fun lastNote(id: String): String? = prefs.getString(id + "_last", null)
    fun setLastNote(id: String, note: String?) {
        if (note == null) prefs.edit().remove(id + "_last").apply()
        else prefs.edit().putString(id + "_last", note).apply()
    }

    /** The two services that used to be hard-coded stay as ordinary entries, so the list is the whole story. */
    private fun seed() {
        if (prefs.getBoolean("seeded", false)) return
        val a = JSONArray()
        a.put(enc(Conn("github", "GitHub", "bearer", "https://api.github.com/user", "")))
        a.put(enc(Conn("gemini", "Google AI Studio", "query",
            "https://generativelanguage.googleapis.com/v1beta/models", "key")))
        prefs.edit().putString("list", a.toString()).putBoolean("seeded", true).apply()
    }

    /** The real address for one request, with the key in the place this connection says. */
    fun urlFor(c: Conn, path: String, query: String, key: String): String {
        var u = c.baseUrl.trim()
        val p = path.trim()
        if (p.isNotEmpty()) {
            if (!u.endsWith("/") && !p.startsWith("/")) u += "/"
            u += p.trimStart('/')
        }
        val q = StringBuilder()
        if (query.trim().isNotEmpty()) q.append(query.trim().trimStart('?'))
        if (c.kind == "query" && c.keyName.isNotBlank()) {
            if (q.isNotEmpty()) q.append('&')
            q.append(c.keyName).append('=').append(URLEncoder.encode(key, "UTF-8"))
        }
        if (q.isNotEmpty()) u += (if (u.contains("?")) "&" else "?") + q
        return u
    }

    /** The same address with the key replaced, for the card and the transcript. */
    fun shownUrl(c: Conn, path: String, query: String): String = urlFor(c, path, query, "••••")

    fun get(c: Conn, path: String, query: String, key: String): Res = try {
        val conn = URL(urlFor(c, path, query, key)).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Accept", "application/json")
        when (c.kind) {
            "bearer" -> conn.setRequestProperty("Authorization", "Bearer $key")
            "header" -> if (c.keyName.isNotBlank()) conn.setRequestProperty(c.keyName, key)
        }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        Res(code, body, null)
    } catch (e: Throwable) {
        Res(-1, "", e.message ?: e.javaClass.simpleName)
    }
}
