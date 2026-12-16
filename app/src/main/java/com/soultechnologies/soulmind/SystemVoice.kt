package com.soultechnologies.soulmind

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Speaks with the phone's own speech engine, in Egyptian Arabic when the device has it
 * (ar-xa-x-arz-local on his Redmi). Offline, small, and no model to download.
 *
 * The rate is never assumed: it is read from the WAV header the engine writes.
 */
class SystemVoice(private val context: Context, private val dir: File) {

    companion object {
        const val PREFERRED = "ar-xa-x-arz-local"
        private val ENDS = charArrayOf('.', '!', '?', '\u061F', '\u2026', '\n', '\u06D4')
        private const val GAP_MS = 60
    }

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var pending: CountDownLatch? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile var ready = false
        private set
    @Volatile var failed: String? = null
        private set
    @Volatile var rate: Int = 0
        private set
    @Volatile var voiceTag: String = ""
        private set
    @Volatile private var stopFlag = false

    private fun listener() = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) { pending?.countDown() }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { pending?.countDown() }
        override fun onError(utteranceId: String?, errorCode: Int) { pending?.countDown() }
    }

    /** Binds the engine and picks the Egyptian voice. Call off the main thread. */
    fun prepare(): Boolean {
        if (ready) return true
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<TextToSpeech>(1)
        try {
            holder[0] = TextToSpeech(context) { status ->
                try {
                    val e = holder[0]
                    if (status != TextToSpeech.SUCCESS || e == null) {
                        failed = "مفيش محرك كلام"
                        return@TextToSpeech
                    }
                    val r = try { e.setLanguage(Locale("ar", "EG")) } catch (x: Throwable) { TextToSpeech.LANG_NOT_SUPPORTED }
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        failed = "مفيش عربي"
                        return@TextToSpeech
                    }
                    val ar = try { e.voices?.filter { it.locale.language == "ar" } ?: emptyList() } catch (x: Throwable) { emptyList() }
                    val pick = ar.firstOrNull { it.name.equals(PREFERRED, ignoreCase = true) }
                        ?: ar.firstOrNull { it.locale.toLanguageTag().lowercase().startsWith("ar-xa-x-arz") }
                        ?: ar.firstOrNull { it.locale.country.equals("EG", ignoreCase = true) }
                    if (pick != null) {
                        try { e.voice = pick } catch (x: Throwable) { }
                        voiceTag = pick.name
                    } else {
                        voiceTag = ar.firstOrNull()?.name ?: "افتراضي"
                    }
                    e.setOnUtteranceProgressListener(listener())
                    tts = e
                    ready = true
                } finally {
                    latch.countDown()
                }
            }
        } catch (x: Throwable) {
            failed = x.message ?: "مفيش محرك كلام"
        }
        try { latch.await(12, TimeUnit.SECONDS) } catch (x: InterruptedException) { }
        if (!ready) failed = failed ?: "المحرك مش رد"
        return ready
    }

    fun stop() {
        stopFlag = true
        try { tts?.stop() } catch (x: Throwable) { }
        try { track?.pause(); track?.flush() } catch (x: Throwable) { }
    }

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

    /** Synthesises each chunk to a WAV, reads its header, and plays it at the rate it declares. */
    fun speak(text: String, onPart: (String) -> Unit = {}) {
        if (!prepare()) return
        val e = tts ?: return
        stopFlag = false
        for (s in sentences(text)) {
            if (stopFlag) break
            onPart(s)
            val f = File(dir, "say_${System.nanoTime()}.wav")
            val l = CountDownLatch(1)
            pending = l
            val id = "u${System.nanoTime()}"
            val res = try { e.synthesizeToFile(s, Bundle(), f, id) } catch (x: Throwable) { TextToSpeech.ERROR }
            if (res != TextToSpeech.SUCCESS) { f.delete(); continue }
            val ok = try { l.await(30, TimeUnit.SECONDS) } catch (x: InterruptedException) { false }
            if (!ok || !f.exists() || f.length() < 64) { f.delete(); continue }
            val wav = readWav(f)
            f.delete()
            if (wav != null && wav.first.isNotEmpty()) {
                rate = wav.second
                play(wav.first, wav.second)
            }
            if (stopFlag) break
            try { Thread.sleep(GAP_MS.toLong()) } catch (x: InterruptedException) { }
        }
        pending = null
    }

    /** Returns mono samples and the sample rate written in the file's own header. */
    private fun readWav(f: File): Pair<ShortArray, Int>? = try {
        val b = f.readBytes()
        if (b.size < 44 || b[0] != 'R'.code.toByte() || b[1] != 'I'.code.toByte()) null else {
            var pos = 12
            var rate = 0
            var channels = 1
            var bits = 16
            var dataStart = -1
            var dataLen = 0
            while (pos + 8 <= b.size) {
                val id = String(b, pos, 4, Charsets.US_ASCII)
                val size = (b[pos + 4].toInt() and 0xff) or ((b[pos + 5].toInt() and 0xff) shl 8) or
                    ((b[pos + 6].toInt() and 0xff) shl 16) or ((b[pos + 7].toInt() and 0xff) shl 24)
                if (id == "fmt ") {
                    channels = (b[pos + 10].toInt() and 0xff) or ((b[pos + 11].toInt() and 0xff) shl 8)
                    rate = (b[pos + 12].toInt() and 0xff) or ((b[pos + 13].toInt() and 0xff) shl 8) or
                        ((b[pos + 14].toInt() and 0xff) shl 16) or ((b[pos + 15].toInt() and 0xff) shl 24)
                    bits = (b[pos + 22].toInt() and 0xff) or ((b[pos + 23].toInt() and 0xff) shl 8)
                } else if (id == "data") {
                    dataStart = pos + 8
                    dataLen = if (size > 0 && pos + 8 + size <= b.size) size else b.size - pos - 8
                    break
                }
                pos += 8 + size + (size and 1)
            }
            if (rate <= 0 || dataStart < 0 || bits != 16) null else {
                val step = if (channels >= 2) 2 else 1
                val n = dataLen / 2 / step
                val out = ShortArray(n)
                for (i in 0 until n) {
                    val o = dataStart + i * step * 2
                    out[i] = ((b[o].toInt() and 0xff) or (b[o + 1].toInt() shl 8)).toShort()
                }
                Pair(out, rate)
            }
        }
    } catch (x: Throwable) { null }

    private fun play(samples: ShortArray, sr: Int) {
        val min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = if (min > 0) min * 2 else 65536
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(size)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        try {
            t.play()
            var off = 0
            while (off < samples.size && !stopFlag) {
                val n = t.write(samples, off, samples.size - off)
                if (n <= 0) break
                off += n
            }
            try { t.stop() } catch (x: Throwable) { }
        } catch (x: Throwable) {
            failed = x.message
        } finally {
            try { t.release() } catch (x: Throwable) { }
            track = null
        }
    }

    fun close() {
        stop()
        try { tts?.shutdown() } catch (x: Throwable) { }
        tts = null
        ready = false
    }
}
