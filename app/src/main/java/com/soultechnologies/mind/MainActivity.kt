package com.soultechnologies.mind

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

class MainActivity : Activity() {

    private val bg = Color.parseColor("#0E1216")
    private val panel = Color.parseColor("#171C21")
    private val userBubble = Color.parseColor("#1E3A33")
    private val ink = Color.parseColor("#E6EDF3")
    private val dim = Color.parseColor("#8B98A5")
    private val accent = Color.parseColor("#6FE3BE")

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var action: Button

    private val history = ArrayList<Pair<String, String>>()
    private var modelReady = false
    private var generating = false
    @Volatile private var stopRequested = false
    private var bubble: TextView? = null
    private var lastUiAt = 0L

    private val modelFile: File by lazy { File(filesDir, "model.gguf") }
    private val nCtx = 2048
    private val nThreads = 4
    private val maxNew = 400

    private val systemPrompt = "أنت عقل أحمد على تليفونه، مساعد شخصي. رد بالعربي المصري، بإيجاز وبساطة، ومتطولش. /no_think"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.nativeInit()
        buildUi()
        if (modelFile.exists()) loadModel() else askForModel(firstRun = true)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bubbleBg(color: Int): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(16).toFloat()
        return d
    }

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(bg)
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(14), dp(14), dp(14), dp(8))

        val title = TextView(this)
        title.text = "Mind"
        title.setTextColor(ink)
        title.textSize = 20f
        title.setTypeface(null, Typeface.BOLD)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val pick = Button(this)
        pick.text = "النموذج"
        pick.textSize = 13f
        pick.isAllCaps = false
        pick.setOnClickListener { askForModel(firstRun = false) }
        header.addView(pick)

        val fresh = Button(this)
        fresh.text = "جديد"
        fresh.textSize = 13f
        fresh.isAllCaps = false
        fresh.setOnClickListener { clearChat() }
        header.addView(fresh)

        root.addView(header)

        status = TextView(this)
        status.text = "بجهز…"
        status.setTextColor(dim)
        status.textSize = 12f
        status.setPadding(dp(16), 0, dp(16), dp(8))
        root.addView(status)

        scroll = ScrollView(this)
        scroll.isFillViewport = true
        chat = LinearLayout(this)
        chat.orientation = LinearLayout.VERTICAL
        chat.setPadding(dp(12), dp(4), dp(12), dp(12))
        scroll.addView(chat, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(10), dp(8), dp(10), dp(12))

        input = EditText(this)
        input.hint = "اكتب هنا"
        input.setTextColor(ink)
        input.setHintTextColor(dim)
        input.textSize = 15f
        input.background = bubbleBg(panel)
        input.setPadding(dp(14), dp(10), dp(14), dp(10))
        input.gravity = Gravity.TOP or Gravity.START
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 5
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        action = Button(this)
        action.text = "ابعت"
        action.isAllCaps = false
        action.setTextColor(Color.parseColor("#08110E"))
        action.background = bubbleBg(accent)
        action.setOnClickListener { if (generating) stopRequested = true else send() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginStart = dp(8)
        row.addView(action, lp)

        root.addView(row)
        setContentView(root)
    }

    private fun addBubble(text: String, fromUser: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(if (fromUser) Color.parseColor("#D9F7EE") else ink)
        tv.textSize = 15f
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(14), dp(10), dp(14), dp(10))
        tv.background = bubbleBg(if (fromUser) userBubble else panel)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = if (fromUser) Gravity.START else Gravity.END
        lp.topMargin = dp(8)
        chat.addView(tv, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun clearChat() {
        if (generating) return
        history.clear()
        chat.removeAllViews()
    }

    private fun askForModel(firstRun: Boolean) {
        if (generating) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            startActivityForResult(i, 42)
        } catch (e: Exception) {
            status.text = "مفيش تطبيق بيختار الملفات"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 42 || resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        copyModel(uri)
    }

    private fun copyModel(uri: android.net.Uri) {
        status.text = "بنقل الملف…"
        Thread {
            try {
                val total = contentResolver.openAssetFileDescriptor(uri, "r")?.length ?: -1L
                contentResolver.openInputStream(uri)!!.use { ins ->
                    modelFile.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var done = 0L
                        var lastShown = -1
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            done += r
                            val pct = if (total > 0) ((done * 100) / total).toInt() else -1
                            if (pct != lastShown) {
                                lastShown = pct
                                runOnUiThread {
                                    status.text = if (pct >= 0) "بنقل الملف… $pct%" else "بنقل الملف… ${done / (1 shl 20)} م.ب"
                                }
                            }
                        }
                    }
                }
                runOnUiThread { loadModel() }
            } catch (e: Exception) {
                runOnUiThread { status.text = "فشل النقل: ${e.message}" }
            }
        }.start()
    }

    private fun loadModel() {
        status.text = "بحمل العقل… (ممكن ياخد دقيقة)"
        modelReady = false
        Thread {
            val t0 = System.currentTimeMillis()
            val err = Engine.nativeLoad(modelFile.absolutePath, nCtx, nThreads)
            val ms = System.currentTimeMillis() - t0
            runOnUiThread {
                if (err == null) {
                    modelReady = true
                    status.text = "جاهز · ${Engine.nativeInfo()} · التحميل ${ms / 1000}ث"
                } else {
                    status.text = "الموديل مشتغلش: $err"
                }
            }
        }.start()
    }

    private fun send() {
        if (!modelReady) { status.text = "النموذج لسه بيجهز"; return }
        if (generating) return
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        addBubble(q, true)
        history.add("user" to q)
        bubble = addBubble("…", false)
        generating = true
        stopRequested = false
        action.text = "قف"

        var prompt = buildPrompt()
        while (prompt.length > 3500 && history.size > 2) {
            history.removeAt(0)
            prompt = buildPrompt()
        }

        Thread {
            val t0 = System.currentTimeMillis()
            if (!Engine.nativeReset()) {
                runOnUiThread { finishTurn("مشكلة في السياق") }
                return@Thread
            }
            val nPrompt = Engine.nativePrompt(prompt)
            if (nPrompt < 0) {
                runOnUiThread { finishTurn("فشل تجهيز الرسالة ($nPrompt)") }
                return@Thread
            }
            val ppMs = System.currentTimeMillis() - t0

            val bytes = ByteArrayOutputStream()
            var count = 0
            var full = ""
            while (count < maxNew && !stopRequested) {
                val piece = Engine.nativeNext(0.7f, 40, 0.95f) ?: break
                if (piece.isEmpty()) continue
                bytes.write(piece)
                count++
                full = decode(bytes.toByteArray())
                if (full.contains("<|im_end|>") || full.contains("<|endoftext|>")) break
                val shown = clean(full)
                val now = System.currentTimeMillis()
                if (now - lastUiAt > 70) {
                    lastUiAt = now
                    val elapsed = (now - t0 - ppMs).coerceAtLeast(1)
                    val tps = count * 1000.0 / elapsed
                    runOnUiThread {
                        bubble?.text = shown
                        status.text = "بيولد · ${"%.1f".format(tps)} توكن/ث · ${count} توكن"
                        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
            }

            val total = System.currentTimeMillis() - t0
            val genMs = (total - ppMs).coerceAtLeast(1)
            val tps = count * 1000.0 / genMs
            val answer = clean(full)
            runOnUiThread {
                bubble?.text = if (answer.isBlank()) "…" else answer
                history.add("assistant" to answer)
                trimHistory()
                finishTurn("خلص · ${"%.1f".format(tps)} توكن/ث · ${count} توكن · تجهيز ${ppMs / 1000}ث")
            }
        }.start()
    }

    private fun finishTurn(message: String) {
        generating = false
        stopRequested = false
        action.text = "ابعت"
        status.text = message
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun trimHistory() {
        while (history.size > 8) history.removeAt(0)
    }

    private fun buildPrompt(): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
        for ((role, text) in history) {
            if (role == "user") sb.append("<|im_start|>user\n").append(text).append("<|im_end|>\n")
            else sb.append("<|im_start|>assistant\n").append(text).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>assistant\n")
        sb.append("</think>\n\n")
        return sb.toString()
    }

    private fun decode(bytes: ByteArray): String {
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return dec.decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun clean(s: String): String {
        var t = s
        for (m in listOf("<|im_end|>", "<|endoftext|>")) {
            val i = t.indexOf(m)
            if (i >= 0) t = t.substring(0, i)
        }
        val close = t.indexOf("</think>")
        if (close >= 0) {
            t = t.substring(close + 8)
        } else if (t.contains("think" + ">")) {
            val g = t.indexOf("think" + ">")
            t = t.substring(g + 6)
        }
        return t.trim()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { Engine.nativeFree() } catch (e: Exception) { }
    }
}
