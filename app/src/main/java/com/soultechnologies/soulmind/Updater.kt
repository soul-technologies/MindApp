package com.soultechnologies.soulmind

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app update from this app's own GitHub releases.
 *
 * The rules exist because the alternative bit us: an updater that trusts whatever it finds in a
 * repository will happily offer another app's APK and then fail with a message that names nothing.
 * So every check is made against this app's own identity, the release has to be one of ours, and
 * the failure says which check failed.
 */
object Updater {

    private const val API = "https://github.com/soul-technologies/MindApp/releases?per_page=100"
    private const val API_URL = "https://api.github.com/repos/soul-technologies/MindApp/releases?per_page=100"
    private const val TAG_PREFIX = "soulmate-"
    private const val ASSET_PREFIX = "Soulmate-"
    private const val MIN_APK_BYTES = 5L * 1024 * 1024
    private const val MAX_APK_BYTES = 512L * 1024 * 1024

    /** Filled by [UpdateResultReceiver] so the settings row can say what the system installer did. */
    @Volatile var lastResult: String? = null

    // Only a resumed Activity presents Android's confirmation. A result arriving while the app
    // is backgrounded is kept until the user brings Soulmate back to the foreground.
    var confirmationReady: (() -> Unit)? = null
    private var pendingConfirmation: Intent? = null

    fun receiveConfirmation(intent: Intent) {
        pendingConfirmation = intent
        confirmationReady?.invoke()
    }

    fun presentConfirmation(activity: android.app.Activity) {
        val intent = pendingConfirmation ?: return
        pendingConfirmation = null
        try { activity.startActivity(intent) }
        catch (e: Exception) {
            lastResult = "مش قادر أفتح شاشة التسطيب: " + (e.message ?: "خطأ")
            android.widget.Toast.makeText(activity, lastResult, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun stagedApk(context: Context): File = File(context.filesDir, "update/pending.apk")

    data class Release(
        val tag: String,
        val version: String,
        val name: String,
        val url: String,
        val bytes: Long,
        val sha256: String?,
    )

    fun installedVersionName(context: Context): String =
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    fun installedVersionCode(context: Context): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    } catch (e: Exception) { 0L }

    /** true when [a] is a strictly newer version than [b]; both are dotted numbers. */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /** The newest release published for this app, or null when there is none. */
    fun latest(): Release? {
        val text = http(API_URL, null, 20_000) ?: return null
        val array = runCatching { org.json.JSONArray(text) }.getOrNull() ?: return null
        var best: Release? = null
        for (i in 0 until array.length()) {
            val root = array.optJSONObject(i) ?: continue
            if (root.optBoolean("draft", false)) continue
            val tag = root.optString("tag_name")
            // Only our own releases: soulmate-1.0 and later. A v0.9.3 or a fork tag is not ours.
            if (!tag.startsWith(TAG_PREFIX)) continue
            val version = tag.removePrefix(TAG_PREFIX)
            if (!version.matches(Regex("\\d+(\\.\\d+)*"))) continue
            val assets = root.optJSONArray("assets") ?: continue
            var url: String? = null
            var name = ""
            var bytes = 0L
            var sha: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                val assetName = a.optString("name")
                // Only the APK this app publishes: Soulmate-1.0.apk and its successors.
                if (!assetName.startsWith(ASSET_PREFIX) || !assetName.endsWith(".apk", ignoreCase = true)) continue
                val u = a.optString("browser_download_url")
                if (!u.startsWith("https://github.com/soul-technologies/MindApp/releases/download/")) continue
                url = u
                name = assetName
                bytes = a.optLong("size", 0L)
                sha = a.optString("digest").removePrefix("sha256:").takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
                break
            }
            // A file too small to be this app is not this app's build, whatever it is called.
            if (url == null || bytes < MIN_APK_BYTES) continue
            val candidate = Release(tag, version, root.optString("name").ifBlank { tag }, url, bytes, sha)
            if (best == null || newer(candidate.version, best.version)) best = candidate
        }
        return best
    }

    /**
     * Downloads and checks the update, returning the APK ready to hand to the installer.
     * Every refusal names the check that failed.
     */
    fun fetch(context: Context, release: Release, progress: (Int) -> Unit): Result<File> {
        val dir = File(context.filesDir, "update").apply { mkdirs() }
        val out = stagedApk(context)
        val part = File(dir, "pending.apk.part")
        if (part.exists() && part.length() > release.bytes) part.delete()
        var attempt = 0
        var last = "التنزيل فشل"
        while (attempt < 3) {
            attempt++
            val start = if (part.exists()) part.length() else 0L
            val conn = (URL(release.url).openConnection() as HttpURLConnection)
            try {
                conn.connectTimeout = 20_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Soulmate/Android")
                if (start > 0) conn.setRequestProperty("Range", "bytes=$start-")
                conn.connect()
                val code = conn.responseCode
                if (code != 200 && code != 206) { last = "السيرفر رجّع $code"; if (code in 400..499) break; continue }
                val from = if (code == 206) start else 0L
                if (from == 0L && part.exists()) part.delete()
                val sent = conn.contentLengthLong
                // The server must send what the release says it holds; a different length is a
                // different file, and installing it would be installing something we did not pick.
                if (code == 200 && sent > 0 && sent != release.bytes) {
                    return Result.failure(IllegalStateException("الملف على السيرفر ${sent} بايت والريبليز بيقول ${release.bytes}"))
                }
                val total = if (release.bytes > 0) release.bytes else sent
                if (total > MAX_APK_BYTES) return Result.failure(IllegalStateException("الملف أكبر من اللازم"))
                var got = from
                conn.inputStream.use { input ->
                    java.io.FileOutputStream(part, from > 0).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            got += n
                            if (got > MAX_APK_BYTES) return Result.failure(IllegalStateException("الملف أكبر من اللازم"))
                            output.write(buffer, 0, n)
                            if (total > 0) progress((got * 100 / total).toInt().coerceIn(0, 100))
                        }
                        output.fd.sync()
                    }
                }
                if (total > 0 && got != total) { last = "التنزيل ناقص ($got من $total بايت)"; continue }
                if (release.sha256 != null) {
                    val hash = sha256(part)
                    if (!release.sha256.equals(hash, ignoreCase = true)) {
                        part.delete()
                        return Result.failure(IllegalStateException("بصمة الملف مش مطابقة — نزّله تاني"))
                    }
                }
                if (!part.renameTo(out)) {
                    part.copyTo(out, overwrite = true); part.delete()
                }
                val problem = verify(context, out)
                return if (problem == null) Result.success(out) else {
                    out.delete()
                    Result.failure(IllegalStateException(problem))
                }
            } catch (t: Throwable) {
                last = t.message ?: t.javaClass.simpleName
            } finally {
                try { conn.disconnect() } catch (e: Exception) { }
            }
        }
        return Result.failure(IllegalStateException(last))
    }

    /** null when the file really is an update of this app; otherwise the reason, in plain words. */
    fun verify(context: Context, apk: File): String? {
        val pm = context.packageManager
        // Android 10's archive parser collects and verifies certificates only when the
        // legacy flag is set, even though SigningInfo needs GET_SIGNING_CERTIFICATES.
        // Request both to read current signers, never accept a missing certificate.
        @Suppress("DEPRECATION")
        val legacy = android.content.pm.PackageManager.GET_SIGNATURES
        val flags = if (Build.VERSION.SDK_INT >= 28) legacy or android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            else legacy
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: return "الملف اللي نزل مش تطبيق صالح"
        if (candidate.packageName != context.packageName) {
            return "التحديث ده لتطبيق تاني (${candidate.packageName})، مش سولميت (${context.packageName})"
        }
        val installed = try { pm.getPackageInfo(context.packageName, flags) } catch (e: Exception) { return "مش قادر أقرا النسخة المتسطبة" }
        val candidateCode = if (Build.VERSION.SDK_INT >= 28) candidate.longVersionCode else candidate.versionCode.toLong()
        val installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        if (candidateCode <= installedCode) {
            return "التحديث أقدم من اللي متسطّب ($installedCode -> $candidateCode)"
        }
        val mine = signers(installed)
        val theirs = signers(candidate)
        if (mine.isEmpty() || theirs.isEmpty()) return "مش قادر أقرا شهادة التوقيع"
        if (mine != theirs) return "التحديث متوقّع بمفتاح تاني، أندرويد مش هيسطّبه فوق التطبيق ده"
        return null
    }

    private fun signers(info: android.content.pm.PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") info.signatures
        return signatures.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }.toSet()
    }

    /** True when this app may ask the system to install a package. */
    fun canInstall(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) context.packageManager.canRequestPackageInstalls() else true

    fun openInstallSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    /**
     * Hands the verified APK to the system installer. Android shows its own confirmation; there is
     * no way around that tap without root, and there should not be.
     */
    fun install(context: Context, apk: File): String? {
        if (!canInstall(context)) return "محتاج تسمح لسولميت إنها تسطّب تطبيقات"
        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("soulmate.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                val intent = Intent(context, UpdateResultReceiver::class.java)
                    .setAction(UpdateResultReceiver.ACTION)
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                else PendingIntent.FLAG_UPDATE_CURRENT
                val pending = PendingIntent.getBroadcast(context, id, intent, flags)
                session.commit(pending.intentSender)
            }
            null
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").run {
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; update(buffer, 0, n) }
        }
        digest().joinToString("") { b -> "%02x".format(b) }
    }

    private fun http(url: String, rangeFrom: Long?, timeoutMs: Int): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection)
        return try {
            conn.connectTimeout = 20_000
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Soulmate/Android")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (rangeFrom != null) conn.setRequestProperty("Range", "bytes=$rangeFrom-")
            conn.connect()
            if (conn.responseCode !in 200..299) null else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (t: Throwable) {
            null
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    }
}

/** The system installer answers here: success, a failure with its message, or waiting for the user. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            Updater.lastResult = if (confirmation == null) "أندرويد ما بعتش شاشة تأكيد التسطيب"
                else "مستني موافقتك على التسطيب"
            if (confirmation != null) Updater.receiveConfirmation(confirmation)
            return
        }
        Updater.lastResult = if (status == PackageInstaller.STATUS_SUCCESS) "تم التحديث" else "التسطيب ما تمش: $message"
    }

    companion object { const val ACTION = "com.soultechnologies.soulmate.UPDATE_RESULT" }
}
