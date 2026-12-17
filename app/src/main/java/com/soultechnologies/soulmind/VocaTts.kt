package com.soultechnologies.soulmind

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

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
        private const val GAP_MS = 90
    }

    @Volatile var failed: String? = null
        private set
    @Volatile var ready = false
        private set
    @Volatile private var stopFlag = false

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    fun modelFile(): File = File(dir, MODEL)
    fun modelsPresent(): Boolean = modelFile().exists()

    /**
     * Downloads the model once into the app's folder. Returns null on success or a short reason.
     * A half-written file never replaces a good one: it lands as .part and is renamed at the end.
     */
    fun download(url: String = URL, progress: (Int) -> Unit = {}): String? {
        val out = modelFile()
        if (out.exists() && out.length() > 1_000_000) return null
        val tmp = File(dir, MODEL + ".part")
        var conn: java.net.HttpURLConnection? = null
        return try {
            dir.mkdirs()
            conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "SoulMind/Android")
            conn.connect()
            if (conn.responseCode != 200) {
                val code = conn.responseCode
                conn.disconnect()
                return "السيرفر رجّع $code على الموديل"
            }
            val total = conn.contentLength
            var got = 0L
            var lastPct = -1
            conn.inputStream.use { ins ->
                tmp.outputStream().use { fos ->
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
                }
            }
            conn.disconnect()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            if (out.length() < 1_000_000) {
                out.delete()
                "الملف نزل ناقص — جرّب تاني"
            } else null
        } catch (t: Throwable) {
            try { tmp.delete() } catch (e: Exception) { }
            try { conn?.disconnect() } catch (e: Exception) { }
            "مش قادر أنزّل الموديل: " + (t.message ?: t.javaClass.simpleName)
        }
    }

    /** Loads espeak and the ONNX session. Returns null on success or a short Arabic reason. */
    fun prepare(): String? {
        if (ready) return null
        if (!modelFile().exists()) return "ملف تايني فوكا مش موجود على التليفون"
        return try {
            if (!Engine.nativeEspeakInit(espeakDataDir())) return "صوت espeak مش محمّل"
            val e = OrtEnvironment.getEnvironment()
            val so = OrtSession.SessionOptions()
            so.setIntraOpNumThreads(4)
            session = e.createSession(modelFile().absolutePath, so)
            env = e
            ready = true
            null
        } catch (t: Throwable) {
            failed = t.message ?: t.javaClass.simpleName
            "مش قادر أحمّل الموديل: $failed"
        }
    }

    /**
     * Where the arz data lives on the phone. The app unpacks it next to the models, and espeak
     * wants the folder that holds its "espeak-ng-data" tree.
     */
    private fun espeakDataDir(): String {
        val direct = File(dir, "espeak-ng-data")
        if (direct.isDirectory) return dir.absolutePath
        val nested = File(dir, "espeak-arz-data/espeak-ng-data")
        if (nested.isDirectory) return File(dir, "espeak-arz-data").absolutePath
        return dir.absolutePath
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
        val e = env ?: return null
        val s = session ?: return null
        val n = enc.ids.size.toLong()
        var tokens: OnnxTensor? = null
        var stress: OnnxTensor? = null
        var voice: OnnxTensor? = null
        var sp: OnnxTensor? = null
        var result: OrtSession.Result? = null
        return try {
            tokens = OnnxTensor.createTensor(e, LongBuffer.wrap(enc.ids.map { it.toLong() }.toLongArray()),
                longArrayOf(1, n))
            stress = OnnxTensor.createTensor(e, LongBuffer.wrap(enc.stress.map { it.toLong() }.toLongArray()),
                longArrayOf(1, n))
            voice = OnnxTensor.createTensor(e, LongBuffer.wrap(longArrayOf(VOICE)), longArrayOf(1))
            sp = OnnxTensor.createTensor(e, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1))
            val feeds = HashMap<String, OnnxTensor>()
            feeds["tokens"] = tokens
            feeds["stress"] = stress
            feeds["voice"] = voice
            feeds["speed"] = sp
            result = s.run(feeds)
            val t = result.get(0) as OnnxTensor
            val fb = t.floatBuffer
            val out = FloatArray(fb.remaining())
            fb.get(out)
            out
        } catch (t: Throwable) {
            failed = t.message ?: t.javaClass.simpleName
            null
        } finally {
            try { result?.close() } catch (e: Exception) { }
            try { tokens?.close() } catch (e: Exception) { }
            try { stress?.close() } catch (e: Exception) { }
            try { voice?.close() } catch (e: Exception) { }
            try { sp?.close() } catch (e: Exception) { }
        }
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
        try { session?.close() } catch (e: Exception) { }
        session = null
        ready = false
    }
}
