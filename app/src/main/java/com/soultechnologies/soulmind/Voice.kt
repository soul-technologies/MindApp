package com.soultechnologies.soulmind

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

/**
 * Speaks with Supertonic 3 (Supertone, OpenRAIL-M), on-device ONNX through sherpa-onnx.
 * Voice F2 is speaker 1 of voice.bin. 44.1 kHz mono.
 *
 * The seven model files are not in the APK. They are downloaded once from the release
 * page or copied in from the phone, so the app stays small and the voice can be swapped.
 */
class Voice(private val dir: File) {

    companion object {
        const val RATE = 44100
        /** Speaker index inside voice.bin: F1=0, F2=1, F3=2, F4=3, F5=4, M1..M5=5..9. */
        const val SID = 1
        /** The seven files the voice needs, in download order. */
        val NAMES = listOf(
            "tts.json",
            "unicode_indexer.bin",
            "voice.bin",
            "duration_predictor.int8.onnx",
            "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx",
            "vocoder.int8.onnx"
        )
        private const val GAP_MS = 120
        /** No boost: the model already peaks near 0.5, and the sample he approved had none. */
        private const val GAIN = 1.0f
        private val ENDS = charArrayOf('.', '!', '?', '\u061F', '\u2026', '\n', '\u06D4')
    }

    @Volatile private var tts: OfflineTts? = null
    @Volatile private var loading = false
    @Volatile private var stopFlag = false
    @Volatile var ready = false
        private set
    /** The rate the engine actually reported last time it spoke, for the settings screen. */
    @Volatile var lastRate: Int = RATE
        private set
    @Volatile var failed: String? = null
        private set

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
                conn.readTimeout = 60000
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

    private fun path(name: String): String = File(dir, name).absolutePath

    /** Loads the model. Call off the main thread; takes a few seconds. */
    fun prepare(): Boolean {
        if (ready) return true
        if (loading) return false
        loading = true
        return try {
            if (!modelsPresent()) { failed = "models missing"; false }
            else {
                if (tts == null) {
                    val cfg = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            supertonic = OfflineTtsSupertonicModelConfig(
                                durationPredictor = path("duration_predictor.int8.onnx"),
                                textEncoder = path("text_encoder.int8.onnx"),
                                vectorEstimator = path("vector_estimator.int8.onnx"),
                                vocoder = path("vocoder.int8.onnx"),
                                ttsJson = path("tts.json"),
                                unicodeIndexer = path("unicode_indexer.bin"),
                                voiceStyle = path("voice.bin")
                            ),
                            numThreads = 2,
                            debug = false,
                            provider = "cpu"
                        ),
                        maxNumSentences = 1,
                        silenceScale = 0.2f
                    )
                    tts = OfflineTts(config = cfg)
                }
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
        return merged.filter { s -> s.any { c -> c.isLetter() } }
    }

    private fun isArabic(s: String): Boolean = s.any { it in '\u0600'..'\u06FF' }

    private fun genConfig(sentence: String): GenerationConfig {
        val lang = if (isArabic(sentence)) "ar" else "en"
        return GenerationConfig(
            silenceScale = 0.2f,
            speed = 1.0f,
            sid = SID,
            numSteps = 5,
            extra = mapOf("lang" to lang)
        )
    }

    /**
     * Speaks the whole text on the calling thread; returns when done or stopped.
     *
     * Speech is produced sentence by sentence, so a separate thread plays whatever has been
     * generated so far while the model is already working on the next sentence. Without that,
     * every full stop costs the whole synthesis time of the following sentence as silence.
     */
    fun speak(text: String, onPart: (String) -> Unit = {}) {
        if (!prepare()) return
        stopFlag = false
        val engine = tts ?: return
        val rate = try { engine.sampleRate() } catch (e: Throwable) { RATE }
        lastRate = rate

        val queue = java.util.concurrent.LinkedBlockingQueue<FloatArray>(8)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val player = Thread {
            var t: AudioTrack? = null
            try {
                while (!stopFlag) {
                    val chunk = queue.poll(120, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (chunk == null) {
                        if (done.get() && queue.isEmpty()) break
                        continue
                    }
                    if (chunk.isEmpty()) continue
                    if (t == null) { t = newTrack(rate); t.play() }
                    write(t, chunk)
                }
            } catch (e: Throwable) {
                failed = e.message ?: e.javaClass.simpleName
            } finally {
                try { t?.stop() } catch (e: Exception) {}
                try { t?.release() } catch (e: Exception) {}
            }
        }
        player.start()
        try {
            for (s in sentences(text)) {
                if (stopFlag) break
                onPart(s)
                val cfg = genConfig(s)
                engine.generateWithConfigAndCallback(text = s, config = cfg) { samples ->
                    if (stopFlag) {
                        0
                    } else {
                        try {
                            queue.put(samples)
                            1
                        } catch (e: Throwable) {
                            failed = e.message ?: e.javaClass.simpleName
                            0
                        }
                    }
                }
                if (stopFlag) break
                queue.put(FloatArray(rate * GAP_MS / 1000))
            }
        } catch (e: Throwable) {
            failed = e.message ?: e.javaClass.simpleName
        } finally {
            done.set(true)
            try { player.join(4000) } catch (e: Exception) {}
        }
    }

    private fun newTrack(rate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = if (min > 0) min * 2 else 65536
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
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(size)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun write(track: AudioTrack, audio: FloatArray) {
        val buf = ShortArray(audio.size) { i ->
            val v = (audio[i] * GAIN).coerceIn(-1f, 1f)
            (v * 32767f).toInt().toShort()
        }
        var off = 0
        while (off < buf.size && !stopFlag) {
            val n = track.write(buf, off, buf.size - off)
            if (n <= 0) break
            off += n
        }
    }

    private fun writeSilence(track: AudioTrack, rate: Int, ms: Int) {
        val n = rate * ms / 1000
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
        try { tts?.release() } catch (e: Exception) {}
        tts = null
        ready = false
    }
}
