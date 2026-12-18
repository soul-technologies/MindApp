package com.soultechnologies.soulmind

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

/**
 * tiny-voca on the phone, end to end: the arz espeak fork phonemises, the Kotlin port repairs the
 * IPA into Cairene surface form, the token table turns it into the model's symbols, the ONNX model
 * speaks, and the samples go straight to an AudioTrack.
 *
 * The model file is not in the APK (27 MB). It is downloaded once, like the other voice, so the app
 * stays small and the voice can be replaced without a new build.
 */
class VocaTts(private val dir: File) {

    companion object {
        const val MODEL = "tiny-voca-neural-egyptian-fp32.onnx"
        /** The model's own home: Apache-2.0, published by its author. One file, 27 MB. */
        const val URL = "https://huggingface.co/oddadmix/tiny-voca-neural-egyptian-code-switching/resolve/main/" + MODEL
        const val RATE = 24000
        /** Speaker 1 in the model is the female voice he approved. */
        const val VOICE = 1L
        /** The exact size the publisher ships. A file that is not this size is not the model. */
        const val EXPECTED = 27_285_164L
        const val MODEL_SHA = "f3099dc042bfb9c66d0f61802c23e11c0f601102c618a751deb3dee4e8716a64"
        /** The eSpeak data archive we publish, pinned by size and hash. */
        const val ESPEAK_ZIP_BYTES = 16_659_060L
        const val ESPEAK_ZIP_SHA = "7e605dc857358eac3b3bc5e1b8b555b703c27a453f773e41d96db8df9279ac5f"
        private const val GAP_MS = 90
    }

    @Volatile var failed: String? = null
        private set
    @Volatile var ready = false
        private set
    @Volatile private var stopFlag = false

    private var loaded = false

    fun modelFile(): File = File(dir, MODEL)

    /** Present means present in full: a truncated file is treated as absent, never loaded. */
    fun modelsPresent(): Boolean {
        val f = modelFile()
        return f.exists() && f.length() == EXPECTED
    }

    /**
     * Downloads the model once, and only accepts it when the size is exactly right.
     *
     * A cut connection is the normal case on a phone, not the exception: every attempt resumes
     * from the bytes already on disk with a Range request, and the file is only moved into place
     * when the byte count matches the publisher's size. Anything else is deleted, so a partial
     * file can never be mistaken for a model and loaded.
     */
    fun download(url: String = URL, progress: (Int) -> Unit = {}): String? {
        val out = modelFile()
        if (modelsPresent()) return null
        try { if (out.exists()) out.delete() } catch (e: Exception) { }
        val tmp = File(dir, MODEL + ".part")
        var lastError = ""
        for (attempt in 1..3) {
            var conn: java.net.HttpURLConnection? = null
            try {
                dir.mkdirs()
                val have = if (tmp.exists()) tmp.length() else 0L
                conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
                conn.connectTimeout = 20000
                conn.readTimeout = 45000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Soulmate/Android")
                if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-")
                conn.connect()
                val code = conn.responseCode
                if (code != 200 && code != 206) {
                    conn.disconnect()
                    lastError = "السيرفر رجّع $code"
                    if (code in 400..499) break
                    continue
                }
                // 200 means the server ignored the Range header: start from zero.
                val base = if (code == 206) have else 0L
                if (base == 0L) { try { tmp.delete() } catch (e: Exception) { } }
                val total = if (conn.contentLengthLong > 0) base + conn.contentLengthLong else EXPECTED
                var got = base
                var lastPct = -1
                conn.inputStream.use { ins ->
                    java.io.FileOutputStream(tmp, base > 0).use { fos ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            got += n
                            if (total > 0) {
                                val pct = (got * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; progress(pct) }
                            }
                        }
                        fos.flush()
                    }
                }
                conn.disconnect()
                if (got == EXPECTED && sha256(tmp) == MODEL_SHA) {
                    if (!tmp.renameTo(out)) {
                        tmp.copyTo(out, overwrite = true)
                        tmp.delete()
                    }
                    return if (modelsPresent()) null else {
                        try { out.delete() } catch (e: Exception) { }
                        "الملف نزل بحجم غلط — جرّب تاني"
                    }
                }
                lastError = "نزل $got من $EXPECTED بايت"
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                try { conn?.disconnect() } catch (e: Exception) { }
            }
            // Keep the .part and try again from where it stopped.
        }
        try { tmp.delete() } catch (e: Exception) { }
        return "مش قادر أنزّل الموديل: $lastError"
    }

    /**
     * Puts the eSpeak data tree on the phone, once, and only accepts a complete one.
     *
     * The APK ships the library but not its data, and without the data eSpeak cannot phonemise a
     * single word. The archive is ours, its hash is pinned, and it is extracted beside the real
     * folder and swapped in only after every entry landed.
     */
    fun provisionEspeak(baseUrl: String, progress: (Int) -> Unit = {}): String? {
        if (espeakDataDir() != null) return null
        val zip = File(dir, "espeak-data.zip.part")
        val staging = File(dir, "espeak-ng-data.new")
        try {
            dir.mkdirs()
            var conn: java.net.HttpURLConnection? = null
            try {
                conn = (java.net.URL(baseUrl.trimEnd('/') + "/espeak-arz-data.zip").openConnection()
                        as java.net.HttpURLConnection)
                conn.connectTimeout = 20000
                conn.readTimeout = 45000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Soulmate/Android")
                conn.connect()
                if (conn.responseCode != 200) return "السيرفر رجّع ${conn.responseCode} على بيانات الصوت"
                val total = conn.contentLengthLong
                var got = 0L
                var lastPct = -1
                conn.inputStream.use { ins ->
                    zip.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            got += n
                            if (total > 0) {
                                val pct = (got * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; progress(pct) }
                            }
                        }
                    }
                }
            } finally {
                try { conn?.disconnect() } catch (e: Exception) { }
            }
            if (zip.length() != ESPEAK_ZIP_BYTES) {
                zip.delete()
                return "بيانات الصوت نزلت ناقصة (${zip.length()} من $ESPEAK_ZIP_BYTES)"
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            zip.inputStream().use { ins ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            val sha = digest.digest().joinToString("") { String.format("%02x", it) }
            if (sha != ESPEAK_ZIP_SHA) {
                zip.delete()
                return "بيانات الصوت مش مطابقة للبصمة"
            }
            if (staging.exists()) staging.deleteRecursively()
            staging.mkdirs()
            var files = 0
            java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    val out = File(staging, e.name)
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { fos -> zin.copyTo(fos, 64 * 1024) }
                    files++
                }
            }
            zip.delete()
            if (files < 5) { staging.deleteRecursively(); return "الملف فاضي — جرّب تاني" }
            val target = File(dir, "espeak-ng-data")
            if (target.exists()) target.deleteRecursively()
            if (!staging.renameTo(target)) {
                staging.copyRecursively(target, overwrite = true)
                staging.deleteRecursively()
            }
            return if (espeakDataDir() != null) null else "بيانات الصوت ناقصة بعد الفك"
        } catch (t: Throwable) {
            try { zip.delete() } catch (e: Exception) { }
            try { staging.deleteRecursively() } catch (e: Exception) { }
            return "مش قادر أنزّل بيانات الصوت: " + (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun sha256(f: File): String = try {
        val d = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                d.update(buf, 0, n)
            }
        }
        d.digest().joinToString("") { String.format("%02x", it) }
    } catch (e: Throwable) { "" }

    /** Loads espeak and the model on the runtime the APK already ships. Null on success. */
    fun prepare(): String? {
        if (ready) return null
        if (!modelsPresent()) return "ملف تايني فوكا مش موجود أو ناقص"
        val dir = espeakDataDir()
        if (dir == null) return "بيانات espeak مش موجودة على التليفون"
        if (!Engine.nativeEspeakInit(dir)) return "espeak مش قادر يقرا بياناته"
        val err = Engine.nativeVocaLoad(modelFile().absolutePath)
        if (err != null) { failed = err; return "مش قادر أحمّل الموديل: $err" }
        loaded = true
        ready = true
        return null
    }

    /**
     * Where the arz data lives on the phone. The app unpacks it next to the models, and espeak
     * wants the folder that holds its "espeak-ng-data" tree.
     */
    private fun espeakDataDir(): String? {
        val roots = listOf(
            File(dir, "espeak-ng-data"),
            File(dir, "espeak-arz-data/espeak-ng-data")
        )
        for (root in roots) {
            // A real tree has the voice file for arz; anything less is not provisioned.
            if (File(root, "voices/!v/ar").exists() || File(root, "lang/arz").exists() ||
                File(root, "voices/arz").exists() || File(root, "phondata").exists()) {
                return root.parentFile?.absolutePath ?: dir.absolutePath
            }
        }
        return null
    }

    /**
     * One sentence of Egyptian Arabic -> the model's tokens. English runs are refused rather than
     * guessed: the phone only carries the arz voice, and a wrong phoneme is worse than a clear no.
     */
    fun encode(text: String): Voca.Encoded? {
        val phrases = ArrayList<Voca.Phrase>()
        for (p in TextPlan.splitPhrases(TextPlan.normalize(text))) {
            val runs = ArrayList<Voca.Run>()
            for (r in TextPlan.runs(p.text)) {
                if (r.kind != "ar") {
                    failed = "في كلام إنجليزي في الجملة — لسه مش متوصل"
                    return null
                }
                val ipa = Engine.nativeIpa(r.text)
                if (ipa.isBlank()) {
                    failed = "espeak مرجّعش نطق للجملة"
                    return null
                }
                val fixed = ipa.trim().split(" ").filter { it.isNotBlank() }
                    .joinToString(" ") { w ->
                        Postprocess.finishWord(Postprocess.prepareWord(w))
                    }
                runs.add(Voca.Run(r.kind, r.text, ipa = fixed, article = r.article))
            }
            phrases.add(Voca.Phrase(p.punct, runs))
        }
        if (phrases.isEmpty()) {
            failed = "مفيش كلام يتنطق"
            return null
        }
        return Voca.encode(phrases)
    }

    /** The model's audio for one encoded sentence, at 24 kHz mono. */
    private fun synth(enc: Voca.Encoded, speed: Float): FloatArray? {
        if (!loaded) return null
        val tokens = LongArray(enc.ids.size) { enc.ids[it].toLong() }
        val stress = LongArray(enc.stress.size) { enc.stress[it].toLong() }
        val out = Engine.nativeVocaRun(tokens, stress, VOICE, speed)
        if (out == null) {
            failed = Engine.nativeVocaError()
            return null
        }
        return out
    }

    /** Speaks on the calling thread; returns when the audio has been played or stopped. */
    fun speak(text: String, speed: Float = 1f): String? {
        val err = prepare()
        if (err != null) return err
        stopFlag = false
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(RATE * 4)
                .build()
            track.play()
            for (sentence in Voice(this.dir).sentences(text)) {
                if (stopFlag) break
                val enc = encode(sentence) ?: continue
                val audio = synth(enc, speed) ?: continue
                if (audio.isEmpty()) continue
                var off = 0
                while (off < audio.size && !stopFlag) {
                    val n = minOf(4096, audio.size - off)
                    track.write(audio, off, n, AudioTrack.WRITE_BLOCKING)
                    off += n
                }
                val gap = FloatArray(RATE * GAP_MS / 1000)
                track.write(gap, 0, gap.size, AudioTrack.WRITE_BLOCKING)
            }
            return failed
        } catch (t: Throwable) {
            failed = t.message ?: t.javaClass.simpleName
            return failed
        } finally {
            try { track?.stop() } catch (e: Exception) { }
            try { track?.release() } catch (e: Exception) { }
        }
    }

    fun stop() { stopFlag = true }

    fun close() {
        try { Engine.nativeVocaClose() } catch (e: Throwable) { }
        loaded = false
        ready = false
    }
}
