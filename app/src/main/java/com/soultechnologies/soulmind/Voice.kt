package com.soultechnologies.soulmind

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

/**
 * Speaks Arabic text with the tiny-voca Levantine voice.
 * Chain: sentence -> CATT diacritizer -> Levantine phonemes -> voice model -> 24 kHz PCM.
 */
class Voice(private val dir: File) {

    companion object {
        const val RATE = 24000
        /** The four files the voice needs. They are not in the APK; they are downloaded or copied in. */
        val NAMES = listOf("voice.onnx", "catt_enc.onnx", "catt_dec.onnx", "en_lex.txt")
        private const val PAUSE_MS = 450
        private val ENDS = charArrayOf('.', '!', '?', '\u061F', '\u2026', '\n', '\u06D4')
    }

    @Volatile private var catt: Catt? = null
    @Volatile private var tts: Tts? = null
    @Volatile private var loading = false
    @Volatile private var stopFlag = false
    @Volatile var ready = false
        private set
    @Volatile var failed: String? = null
        private set

    private val voiceFile = File(dir, "voice.onnx")
    private val encFile = File(dir, "catt_enc.onnx")
    private val decFile = File(dir, "catt_dec.onnx")

    fun fileFor(name: String): File = File(dir, name)

    fun modelsPresent(): Boolean = NAMES.all { File(dir, it).exists() }

    fun missing(): List<String> = NAMES.filter { !File(dir, it).exists() }

    /**
     * Downloads the missing files from a release asset folder. Returns null on success,
     * or a short reason. Calls progress(percent) as bytes arrive.
     */
    fun download(baseUrl: String, progress: (Int) -> Unit): String? {
        val total = NAMES.size
        for ((i, name) in NAMES.withIndex()) {
            val out = File(dir, name)
            if (out.exists()) continue
            val tmp = File(dir, name + ".part")
            var conn: java.net.HttpURLConnection? = null
            try {
                conn = (java.net.URL(baseUrl.trimEnd('/') + "/" + name).openConnection()
                        as java.net.HttpURLConnection)
                conn.connectTimeout = 20000
                conn.readTimeout = 40000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode != 200) {
                    val code = conn.responseCode
                    conn.disconnect()
                    return "السيرفر رجّع $code على $name"
                }
                val len = conn.contentLengthLong
                conn.inputStream.use { ins ->
                    tmp.outputStream().use { outs ->
                        val buf = ByteArray(1 shl 20)
                        var done = 0L
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            outs.write(buf, 0, r)
                            done += r
                            val pct = if (len > 0) ((done * 100L) / len).toInt() else 0
                            progress(((i * 100) + pct) / total)
                        }
                    }
                }
                conn.disconnect()
                if (len > 0 && tmp.length() != len) {
                    tmp.delete()
                    return "الملف ناقص: $name"
                }
                if (!tmp.renameTo(out)) { tmp.copyTo(out, true); tmp.delete() }
            } catch (e: Throwable) {
                try { conn?.disconnect() } catch (x: Exception) {}
                tmp.delete()
                return (e.message ?: e.javaClass.simpleName) + " — $name"
            }
        }
        return if (modelsPresent()) null else "ملفات ناقصة"
    }

    /** Loads both ONNX sessions. Call off the main thread. */
    fun prepare(): Boolean {
        if (ready) return true
        if (loading) return false
        loading = true
        return try {
            if (!modelsPresent()) { failed = "models missing"; false }
            else {
                if (catt == null) catt = Catt(encFile.absolutePath, decFile.absolutePath)
                EnLex.loadFrom(File(dir, "en_lex.txt"))
                if (tts == null) tts = Tts(voiceFile.absolutePath)
                ready = true
                true
            }
        } catch (e: Throwable) {
            failed = e.message ?: e.javaClass.simpleName
            false
        } finally {
            loading = false
        }
    }

    fun stop() {
        stopFlag = true
    }

    /** Splits into speakable sentences; short fragments are joined so the voice keeps its rhythm. */
    fun sentences(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            if (ch == '*' || ch == '#' || ch == '`' || ch == '>' || ch == '|') continue
            sb.append(ch)
            if (ch in ENDS) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                sb.setLength(0)
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        val merged = ArrayList<String>()
        var buf = ""
        for (s in out) {
            buf = if (buf.isEmpty()) s else "$buf $s"
            if (buf.length >= 24) { merged.add(buf); buf = "" }
        }
        if (buf.isNotEmpty()) merged.add(buf)
        return merged.filter { it.any { c -> c in '\u0621'..'\u064A' } }
    }

    private fun synth(sentence: String): FloatArray? {
        val c = catt ?: return null
        val t = tts ?: return null
        val phones = Mixed.sentencePhones(sentence, c)
        if (phones.isEmpty()) return null
        val ids = ArrayList<Int>(phones.size + 2)
        val stress = ArrayList<Int>(phones.size + 2)
        ids.add(1); stress.add(0)
        for (p in phones) {
            ids.add(Vocab.IDS[p.p] ?: 4)
            stress.add(p.stress)
        }
        ids.add(2); stress.add(0)
        val (audio, _) = t.synth(ids, stress)
        return audio
    }

    /** Speaks the whole text on the calling thread; returns when done or stopped. */
    fun speak(text: String, onPart: (String) -> Unit = {}) {
        if (!prepare()) return
        stopFlag = false
        val parts = sentences(text)
        var track: AudioTrack? = null
        try {
            for (s in parts) {
                if (stopFlag) break
                onPart(s)
                val audio = synth(s) ?: continue
                if (stopFlag) break
                if (track == null) track = newTrack()
                track.play()
                write(track, audio)
                writeSilence(track, PAUSE_MS)
            }
        } catch (e: Throwable) {
            failed = e.message ?: e.javaClass.simpleName
        } finally {
            try { track?.stop() } catch (e: Exception) {}
            try { track?.release() } catch (e: Exception) {}
        }
    }

    private fun newTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = if (min > 0) min * 2 else 32768
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(size)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun write(track: AudioTrack, audio: FloatArray) {
        var peak = 0f
        for (v in audio) { val a = if (v < 0) -v else v; if (a > peak) peak = a }
        val gain = if (peak > 0.0001f) 0.95f / peak else 1f
        val buf = ShortArray(audio.size) { i ->
            val v = (audio[i] * gain).coerceIn(-1f, 1f)
            (v * 32767f).toInt().toShort()
        }
        var off = 0
        while (off < buf.size && !stopFlag) {
            val n = track.write(buf, off, buf.size - off)
            if (n <= 0) break
            off += n
        }
    }

    private fun writeSilence(track: AudioTrack, ms: Int) {
        val n = RATE * ms / 1000
        val buf = ShortArray(n)
        var off = 0
        while (off < n && !stopFlag) {
            val w = track.write(buf, off, n - off)
            if (w <= 0) break
            off += w
        }
    }

    fun close() {
        stop()
        try { catt?.close() } catch (e: Exception) {}
        try { tts?.close() } catch (e: Exception) {}
        catt = null; tts = null; ready = false
    }
}
