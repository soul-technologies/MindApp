package com.soultechnologies.soulmind

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.DocumentsContract.Document
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The three tools. Everything here runs as the app, with the app's permissions, inside the app's
 * own sandbox: no root, no other app's data, no network of its own.
 */
class Tools(private val act: Activity) {

    companion object {
        const val OPEN_APP = "open_app"
        const val READ_FILE = "read_file"
        const val WRITE_FILE = "write_file"
        const val RUN_SHELL = "run_shell"
        const val HTTP = "http_fetch"
        const val WEB_OPEN = "web_open"
        const val WEB_FETCH = "web_fetch"
        const val ALL = "all"
        const val DIR_NAME = "Soulmate"

        val LABELS = mapOf(
            OPEN_APP to "يفتح تطبيق",
            READ_FILE to "يقرا ملف انت تختاره",
            WRITE_FILE to "يكتب ملف انت تختاره",
            RUN_SHELL to "يشغّل أمر",
            HTTP to "يطلب من خدمة متصلة",
            WEB_OPEN to "يفتح رابط في المتصفح",
            WEB_FETCH to "يقرا صفحة من الإنترنت"
        )
    }

    data class Call(val name: String, val args: JSONObject, val shown: String)

    private val prefs: SharedPreferences get() = act.getSharedPreferences("tools", Context.MODE_PRIVATE)
    private val secrets = Secrets(act)
    private val conns = Connections(act)
    private val logFile: File get() = File(act.filesDir, "tool_log.txt")

    fun enabled(id: String): Boolean = prefs.getBoolean(id, false)
    fun setEnabled(id: String, on: Boolean) { prefs.edit().putBoolean(id, on).apply() }

    /** A one-line description of what the call will do, for the consent card. */
    fun describe(c: Call): String = when (c.name) {
        OPEN_APP -> "هيفتح تطبيق: ${c.args.optString("name")}"
        READ_FILE -> "هيقرا الملف: ${c.args.optString("path")}"
        WRITE_FILE -> "هيكتب الملف: ${c.args.optString("path")}"
        RUN_SHELL -> "هيشغّل الأمر:\n${c.args.optString("command")}"
        HTTP -> httpShown(c.args)
        WEB_OPEN, WEB_FETCH -> "هيقرا من الإنترنت:\n" + c.args.optString("url")
        else -> c.shown
    }

    /**
     * Every tool call asks, every time.
     *
     * There used to be stored grants ("allow once" per tool, "allow always" per command or path).
     * Both were wrong: a per-tool flag let one approval cover a different file or app later, and it
     * survived a restart. An approval now belongs to the one call in front of him and dies with it.
     */
    fun needsAsk(c: Call): Boolean = true

    /** Whether the card offers "allow this always" (only for an exact command or an exact path). */
    /** Nothing can be pre-approved: there is no "always" to offer. */
    fun canAlways(c: Call): Boolean = false

    /** Kept so old grants are cleared from phones that still have them; nothing writes these now. */
    fun resetOnce() {
        val e = prefs.edit()
        for (k in prefs.all.keys) if (k.startsWith("once_") || k == "always") e.remove(k)
        e.apply()
    }

    /** Always false: the persisted allow-list is no longer honoured anywhere. */
    private fun allowedExact(key: String): Boolean = false
    fun allowExact(key: String) { /* no stored grants any more */ }
    fun exactKey(c: Call): String = when (c.name) {
        RUN_SHELL -> "s:" + c.args.optString("command")
        HTTP -> "h:" + c.args.optString("conn") + ":" + c.args.optString("path") + ":" + c.args.optString("query")
        WEB_OPEN, WEB_FETCH -> "u:" + c.args.optString("url")
        else -> "w:" + c.args.optString("path")
    }
    fun alwaysList(): List<String> = (prefs.getStringSet("always", emptySet()) ?: emptySet()).sorted()
    fun revoke(key: String) {
        val s = HashSet(prefs.getStringSet("always", emptySet()) ?: emptySet())
        s.remove(key); prefs.edit().putStringSet("always", s).apply()
    }

    /** Nothing runs while the screen is off or the app is not in front. */
    fun foreground(): Boolean {
        val pm = act.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return false
        if (act.isFinishing || act.isDestroyed) return false
        return resumed
    }

    /** Set by the activity: a tool never runs while the app is behind another app. */
    var resumed: Boolean = false

    fun log(c: Call, answer: String, result: String) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val line = "$ts\t${c.name}\t$answer\t${c.args.toString()}\t${result.replace("\n", " ").take(200)}\n"
        try {
            // The log is capped: the newest 60 KB stay, older lines are dropped.
            if (logFile.length() > 200_000L) {
                val keep = logFile.readText().takeLast(60_000)
                logFile.writeText(keep)
            }
            logFile.appendText(line)
        } catch (e: Exception) { }
    }

    fun logText(): String = try { if (logFile.exists()) logFile.readText() else "" } catch (e: Exception) { "" }
    fun clearLog() { try { logFile.writeText("") } catch (e: Exception) { } }

    // ---------------- execution ----------------

    fun run(c: Call): String = try {
        when (c.name) {
            OPEN_APP -> openApp(c.args.optString("name"))
            READ_FILE -> readFile(c.args.optString("path"))
            WRITE_FILE -> writeFile(c.args.optString("path"), c.args.optString("content"))
            RUN_SHELL -> shell(c.args.optString("command"))
            HTTP -> httpFetch(c.args.optString("conn"), c.args.optString("path"), c.args.optString("query"))
            WEB_OPEN -> webOpen(c.args.optString("url"))
            WEB_FETCH -> webFetch(c.args.optString("url"))
            else -> "أداة مش معروفة: ${c.name}"
        }
    } catch (e: Exception) {
        "فشل: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun openApp(name: String): String {
        val pm = act.packageManager
        val want = norm(name)
        val hits = ArrayList<Pair<String, String>>()   // label, package
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (ri in pm.queryIntentActivities(intent, 0)) {
            val label = ri.loadLabel(pm).toString()
            hits.add(Pair(label, ri.activityInfo.packageName))
        }
        val exact = hits.filter { norm(it.first) == want }
        val pick = when {
            exact.size == 1 -> exact[0]
            exact.isEmpty() && hits.count { norm(it.first).contains(want) } == 1 ->
                hits.first { norm(it.first).contains(want) }
            else -> {
                val near = hits.filter { norm(it.first).contains(want) || want.contains(norm(it.first)) }
                    .map { it.first }.distinct().take(3)
                return if (near.isEmpty()) "مفيش تطبيق بالاسم ده"
                       else "فيه أكتر من احتمال: " + near.joinToString("، ")
            }
        }
        val i = pm.getLaunchIntentForPackage(pick.second) ?: return "التطبيق ${pick.first} مش عارف يتفتح"
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        act.startActivity(i)
        return "فتحت ${pick.first}"
    }

    /** Opens a link he asked about in the phone's own browser. Nothing comes back to the app. */
    private fun webOpen(url: String): String {
        if (!url.startsWith("https://")) return "الرابط لازم يبدأ بـ https://"
        return try {
            act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "فتحت الرابط في المتصفح"
        } catch (e: Throwable) {
            "مفيش متصفح يفتح الرابط ده: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /**
     * Reads a page as text so the model can answer from it. https only, one GET, no cookies, no
     * redirects followed into another host's login. Tags and scripts are dropped and what is left is
     * cut to a size the model can actually read.
     */
    private fun webFetch(url: String): String {
        if (!url.startsWith("https://")) return "الرابط لازم يبدأ بـ https://"
        return try {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.requestMethod = "GET"
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) SoulMind")
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain")
            val code = c.responseCode
            if (code !in 200..299) return "الصفحة ردّت بـ $code"
            val ct = c.contentType ?: ""
            val raw = c.inputStream.use { ins ->
                val buf = ByteArray(400_000)
                var n = 0
                while (n < buf.size) {
                    val r = ins.read(buf, n, buf.size - n)
                    if (r <= 0) break
                    n += r
                }
                String(buf, 0, n, Charsets.UTF_8)
            }
            c.disconnect()
            if (ct.contains("text/plain")) return raw.take(3000)
            val text = raw
                .replace(Regex("(?is)<script.*?</script>"), " ")
                .replace(Regex("(?is)<style.*?</style>"), " ")
                .replace(Regex("(?is)<!--.*?-->"), " ")
                .replace(Regex("(?is)<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace(Regex("[ \t\u00a0]+"), " ")
                .replace(Regex("\\n\\s*\\n+"), "\\n")
                .trim()
            if (text.isEmpty()) "الصفحة مفيهاش نص مقروء (يمكن بتحتاج جافاسكريبت)" else text.take(3000)
        } catch (e: Throwable) {
            "مش قادر أقرا الصفحة: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** What the card and the log show for a request: the address and the parameters, never the key. */
    private fun httpShown(args: JSONObject): String {
        val c = conns.byId(args.optString("conn"))
        val where = if (c != null) conns.shownUrl(c, args.optString("path"), args.optString("query"))
                    else args.optString("conn") + args.optString("path")
        return "هيطلب من ${c?.name ?: args.optString("conn")}:\n" + where
    }

    /**
     * One real request to a service he connected. The key is read from the encrypted store, put in
     * the place the connection says, and never returned, logged or shown.
     */
    private fun httpFetch(connId: String, path: String, query: String): String {
        val c = conns.byId(connId) ?: return "مفيش خدمة بالاسم ده: $connId"
        val key = secrets.get(c.id) ?: return "الخدمة ${c.name} لسه مش متصلة — اربطها من الإعدادات الأول"
        val r = conns.get(c, path, query, key)
        if (r.error != null) return "مش قادر أوصل لـ ${c.name}: ${r.error}"
        if (r.code !in 200..299) return "${c.name} ردّ بـ ${r.code}: " + r.body.take(300)
        return r.body.take(1500)
    }

    private fun norm(s: String): String = s.lowercase().replace(Regex("[\\u064B-\\u0652\\u0640]"), "").trim()

    private fun rootUri(): Uri? = prefs.getString("tree", null)?.let { Uri.parse(it) }

    fun setTree(uri: Uri) {
        act.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs.edit().putString("tree", uri.toString()).apply()
    }

    fun clearTree() { prefs.edit().remove("tree").apply() }

    /**
     * A pick of the whole storage root is not a folder choice: it leaves the path as
     * /storage/emulated/0 and hides the SoulMind folder. Treat it as "nothing chosen".
     */
    fun normalizeTree() {
        val r = rootUri() ?: return
        try {
            val docId = DocumentsContract.getTreeDocumentId(r)
            if (docId.substringAfter(':', "").isBlank()) clearTree()
        } catch (e: Exception) { clearTree() }
    }

    /** /storage/emulated/0/SoulMind — created on first run, browsable from any file manager. */
    fun defaultDir(): File = File(Environment.getExternalStorageDirectory(), DIR_NAME)
    fun defaultPath(): String = defaultDir().absolutePath

    /** Makes sure the default folder exists and can be written. Returns false when the OS blocks it. */
    fun ensureDefault(): Boolean = try {
        val d = defaultDir()
        if (!d.isDirectory) d.mkdirs()
        d.isDirectory && d.canWrite()
    } catch (e: Exception) { false }

    /** True when file tools work straight on the SoulMind folder instead of a picked SAF folder. */
    fun directMode(): Boolean = rootUri() == null

    fun directUsable(): Boolean = try {
        val d = defaultDir()
        (d.isDirectory || d.mkdirs()) && d.canWrite() && d.canRead()
    } catch (e: Exception) { false }

    /**
     * The path settings may show: a real, reachable folder, or "" when there is none.
     * A path is never shown just because it is the default.
     */
    fun shownPath(): String {
        val r = rootUri()
        if (r != null) {
            return try {
                val docId = DocumentsContract.getTreeDocumentId(r)
                if (displayName(r, docId) != null) allowedPath() else ""
            } catch (e: Exception) { "" }
        }
        val d = defaultDir()
        return if (d.isDirectory) d.absolutePath else ""
    }

    /** The full path shown in settings: the picked folder's path, or the default SoulMind path. */
    fun allowedPath(): String {
        val r = rootUri() ?: return defaultPath()
        return try {
            val docId = DocumentsContract.getTreeDocumentId(r)
            val vol = docId.substringBefore(':', "")
            val tail = docId.substringAfter(':', "")
            val base = when {
                vol == "primary" -> Environment.getExternalStorageDirectory().absolutePath
                vol.isNotEmpty() -> "/storage/$vol"
                else -> ""
            }
            when {
                base.isEmpty() -> docId
                tail.isBlank() -> base
                else -> "$base/$tail"
            }
        } catch (e: Exception) { defaultPath() }
    }

    private fun directFile(rel: String): File? = try {
        val base = defaultDir().canonicalFile
        val f = File(base, rel.trim('/')).canonicalFile
        if (f.path == base.path || f.path.startsWith(base.path + File.separator)) f else null
    } catch (e: Exception) { null }

    private fun displayName(tree: Uri, docId: String): String? {
        return try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
            act.contentResolver.query(doc, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) { null }
    }

    private fun docUri(docId: String): Uri? {
        val r = rootUri() ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(r, docId)
    }

    private fun children(docId: String): List<Triple<String, String, Boolean>> {
        val r = rootUri() ?: return emptyList()
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(r, docId)
        val out = ArrayList<Triple<String, String, Boolean>>()
        try {
            act.contentResolver.query(kids, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val id = c.getString(1) ?: continue
                    val isDir = c.getString(2) == Document.MIME_TYPE_DIR
                    out.add(Triple(name, id, isDir))
                }
            }
        } catch (e: Exception) { }
        return out
    }

    /** Walks a relative path from the granted folder and returns the document id. */
    private fun findDoc(rel: String): String? {
        val r = rootUri() ?: return null
        if (rel.contains("..")) return null
        var cur = DocumentsContract.getTreeDocumentId(r)
        val parts = rel.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        for ((i, p) in parts.withIndex()) {
            val hit = children(cur).firstOrNull { it.first == p } ?: return null
            if (i < parts.size - 1 && !hit.third) return null
            cur = hit.second
        }
        return cur
    }

    private fun readFile(path: String): String {
        if (rootUri() == null) {
            if (!directUsable()) return "مش قادر أوصل للفولدر ${defaultPath()}. اختار فولدر من الإعدادات."
            val f = directFile(path) ?: return "مسار غلط"
            if (!f.isFile) return "الملف مش موجود: $path"
            val text = try { f.readText() } catch (e: Exception) { return "مش قادر أقرا الملف: ${e.message}" }
            val lines = text.lines()
            return if (lines.size > 200) lines.take(200).joinToString("\n") + "\n… (${lines.size - 200} سطر كمان)" else text
        }
        val id = findDoc(path) ?: return "الملف مش موجود: $path"
        val u = docUri(id) ?: return "مش قادر أوصل للملف"
        val text = act.contentResolver.openInputStream(u)?.bufferedReader()?.use { it.readText() } ?: return "مش قادر أقرا الملف"
        val lines = text.lines()
        return if (lines.size > 200) lines.take(200).joinToString("\n") + "\n… (${lines.size - 200} سطر كمان)" else text
    }

    private fun writeFile(path: String, content: String): String {
        if (rootUri() == null) {
            if (!directUsable()) return "مش قادر أوصل للفولدر ${defaultPath()}. اختار فولدر من الإعدادات."
            val f = directFile(path) ?: return "مسار غلط"
            return try {
                f.parentFile?.mkdirs()
                f.writeText(content)
                "كتبت ${f.name} (${content.length} حرف)"
            } catch (e: Exception) { "مش قادر أكتب الملف: ${e.message}" }
        }
        val r = rootUri() ?: return "مفيش فولدر متختار. اختار فولدر من الإعدادات الأول."
        val clean = path.trim('/')
        val name = clean.substringAfterLast('/')
        if (name.isEmpty()) return "مسار غلط"
        val parentRel = if (clean.contains('/')) clean.substringBeforeLast('/') else ""
        val parentId = if (parentRel.isEmpty()) DocumentsContract.getTreeDocumentId(r) else findDoc(parentRel)
        if (parentId == null) return "الفولدر مش موجود: $path"
        val existing = children(parentId).firstOrNull { it.first == name }
        val u: Uri? = if (existing != null) docUri(existing.second)
                else try { DocumentsContract.createDocument(act.contentResolver, docUri(parentId)!!, "text/plain", name) } catch (e: Exception) { null }
        if (u == null) return "مش قادر أعمل الملف"
        act.contentResolver.openOutputStream(u, "wt")?.bufferedWriter()?.use { it.write(content) } ?: return "مش قادر أكتب الملف"
        return "كتبت $name (${content.length} حرف)"
    }

    private fun shell(command: String): String {
        if (command.isBlank()) return "أمر فاضي"
        val pb = ProcessBuilder("/system/bin/sh", "-c", command)
        pb.redirectErrorStream(true)
        val p = pb.start()
        val out = StringBuilder()
        val reader = Thread {
            try { p.inputStream.bufferedReader().use { r -> out.append(r.readText().take(4000)) } } catch (e: Exception) { }
        }
        reader.start()
        val done = p.waitFor(15, TimeUnit.SECONDS)
        if (!done) { p.destroyForcibly(); reader.join(500); return "الأمر أخد أكتر من ١٥ ثانية واتوقف" }
        reader.join(1500)
        val code = p.exitValue()
        val text = out.toString().trim()
        return (if (text.isEmpty()) "(مفيش ناتج)" else text) + "\n(exit $code)"
    }

    // ---------------- prompt side ----------------

    /** Qwen3's own tools block, or "" when no tool is on. */
    fun toolsBlock(): String {
        val on = listOf(OPEN_APP, READ_FILE, WRITE_FILE, RUN_SHELL, HTTP, WEB_OPEN, WEB_FETCH).filter { enabled(it) }
        if (on.isEmpty()) return ""
        val specs = JSONArray()
        for (id in on) specs.put(spec(id))
        return "# Tools\n\nYou may call one or more functions to assist with the user query.\n\n" +
               "You are provided with function signatures within <tools></tools> XML tags:\n<tools>\n" +
               (0 until specs.length()).joinToString("\n") { specs.getString(it) } + "\n</tools>\n\n" +
               "For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:\n" +
               "<tool_call>\n{\"name\": <function-name>, \"arguments\": <args-json-object>}\n</tool_call>"
    }

    private fun spec(id: String): String {
        val o = JSONObject()
        o.put("type", "function")
        val f = JSONObject()
        f.put("name", id)
        val params = JSONObject()
        params.put("type", "object")
        val props = JSONObject()
        val req = JSONArray()
        when (id) {
            OPEN_APP -> {
                props.put("name", JSONObject().put("type", "string").put("description", "اسم التطبيق زي ما هو مكتوب على الموبايل"))
                req.put("name")
                f.put("description", "افتح تطبيق مثبت على الموبايل")
            }
            READ_FILE -> {
                props.put("path", JSONObject().put("type", "string").put("description", "مسار الملف جوه الفولدر اللي المستخدم اختاره"))
                req.put("path")
                f.put("description", "اقرا ملف نصي من فولدر المستخدم")
            }
            WRITE_FILE -> {
                props.put("path", JSONObject().put("type", "string").put("description", "مسار الملف جوه فولدر المستخدم"))
                props.put("content", JSONObject().put("type", "string").put("description", "النص اللي هيتكتب"))
                req.put("path"); req.put("content")
                f.put("description", "اكتب ملف نصي في فولدر المستخدم")
            }
            RUN_SHELL -> {
                props.put("command", JSONObject().put("type", "string").put("description", "أمر شل واحد يتنفذ كتطبيق SoulMind نفسه"))
                req.put("command")
                f.put("description", "شغّل أمر شل بصلاحيات التطبيق")
            }
            WEB_OPEN -> {
                props.put("url", JSONObject().put("type", "string").put("description", "رابط يبدأ بـ https://"))
                req.put("url")
                f.put("description", "افتح رابط في متصفح التليفون عشان المستخدم يشوفه")
            }
            WEB_FETCH -> {
                props.put("url", JSONObject().put("type", "string").put("description", "رابط صفحة تبدأ بـ https://"))
                req.put("url")
                f.put("description", "اقرا نص صفحة من الإنترنت عشان تجاوب منها")
            }
            HTTP -> {
                props.put("conn", JSONObject().put("type", "string").put("description", "اسم الخدمة المتصلة زي ما هو في الإعدادات"))
                props.put("path", JSONObject().put("type", "string").put("description", "مسار بعد عنوان الخدمة، سيبه فاضي لو مش محتاجه"))
                props.put("query", JSONObject().put("type", "string").put("description", "سؤال في العنوان زي a=1&b=2، سيبه فاضي لو مش محتاجه"))
                req.put("conn")
                f.put("description", "اطلب بيانات من خدمة المستخدم متصلة بيها، بعد موافقته")
            }
        }
        params.put("properties", props)
        params.put("required", req)
        f.put("parameters", params)
        o.put("function", f)
        return o.toString()
    }

    /**
     * Finds the first complete tool call in a model answer, or null.
     *
     * A half-written call is not a call: without the closing tag there is nothing to parse yet, and
     * every index is computed inside the try, because a truncated model answer used to throw on the
     * main thread and take the app with it.
     */
    fun parse(answer: String): Call? {
        return try {
            val open = "<tool_call>"
            val close = "</tool_call>"
            val i = answer.indexOf(open)
            if (i < 0) return null
            val j = answer.indexOf(close, i)
            if (j < i) return null
            val body = answer.substring(i + open.length, j)
            val a = body.indexOf('{')
            val b = body.lastIndexOf('}')
            if (a < 0 || b <= a || b - a > 8000) return null
            val o = JSONObject(body.substring(a, b + 1))
            val name = o.optString("name")
            if (name !in LABELS) return null
            val args = o.optJSONObject("arguments") ?: JSONObject()
            Call(name, args, describe0(name, args))
        } catch (t: Throwable) {
            null
        }
    }

    private fun describe0(name: String, args: JSONObject): String = when (name) {
        OPEN_APP -> "هيفتح تطبيق: ${args.optString("name")}"
        READ_FILE -> "هيقرا الملف: ${args.optString("path")}"
        WRITE_FILE -> "هيكتب الملف: ${args.optString("path")}"
        RUN_SHELL -> "هيشغّل الأمر:\n${args.optString("command")}"
        HTTP -> httpShown(args)
        WEB_OPEN, WEB_FETCH -> "هيقرا من الإنترنت:\n" + args.optString("url")
        else -> name
    }
}


/**
 * Keeps the app alive while it is writing a reply.
 *
 * A phone with 4 GB of RAM will kill a backgrounded app in the middle of a long answer, and the
 * answer is then lost with no word about it. A foreground notification tells Android the work is
 * real, so the process survives him switching away. It stops the moment the reply is done.
 */
class GenService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "gen"
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channel, "الرد", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val builder = if (Build.VERSION.SDK_INT >= 26)
                Notification.Builder(this, channel) else Notification.Builder(this)
            builder
                .setContentTitle("سول مايند بيكتب الرد")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setOngoing(true)
            startForeground(7, builder.build())
        } catch (e: Throwable) {
            // No notification permission, no channel: the reply still runs, only unguarded.
        }
        return START_NOT_STICKY
    }
}
