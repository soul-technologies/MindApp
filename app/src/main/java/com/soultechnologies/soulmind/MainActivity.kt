package com.soultechnologies.soulmind

import android.app.Activity
import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val bgPage = Color.parseColor("#0F1012")
    private val bgHeader = Color.parseColor("#121214")
    private val bubbleUser = Color.parseColor("#2A2118")
    private val bubbleModel = Color.parseColor("#17171A")
    private val ink = Color.parseColor("#F3EFE7")
    private val dim = Color.parseColor("#9A938A")
    private val line = Color.parseColor("#242427")
    private val accent = Color.parseColor("#D9A05B")

    private lateinit var store: Store
    private lateinit var current: Store.Conv

    private lateinit var list: RecyclerView
    private val chatRows = ArrayList<Row>()
    private var chatAdapter: ChatAdapter? = null
    private var draft: Row.Draft? = null
    private var streamCtl: TextView? = null
    private lateinit var speedLabel: TextView
    private lateinit var dot: View
    private lateinit var modelLabel: TextView
    private lateinit var input: EditText
    private lateinit var action: Button
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var convList: LinearLayout
    private lateinit var search: EditText
    private lateinit var voice: Voice
    private lateinit var vocaTts: VocaTts
    private lateinit var systemVoice: SystemVoice
    private lateinit var secrets: Secrets
    private lateinit var speakBtn: TextView
    private var autoSpeak = false
    private var voiceBusy = false
    /** True while the first sentence is still being synthesised, so the button never looks dead. */
    private var voiceLoading = false
    private lateinit var tools: Tools
    private var speakingCtl: TextView? = null

    private var modelReady = false
    private var generating = false
    @Volatile private var stopRequested = false
    private var lastUiAt = 0L
    private var saveWarnedAt = 0L
    /** The message he chose to reply to, waiting for the next send. */
    private var replyTo: String? = null
    /** The quote this turn is answering, so the reply shows it too. */
    private var turnQuote: String? = null

    private val modelFile: File by lazy { File(filesDir, "model.gguf") }

    /**
     * Every llama call goes through this one lock. The native side keeps process-global handles,
     * so a reload, a sampler change or a free that overlaps a live generation would free memory
     * the worker is still reading. One lock, and a reload that refuses while it is busy.
     */
    private val engineLock = Any()
    @Volatile private var engineLoading = false

    /** Survives a restart, so the next launch can say which stage died even on a native kill. */
    private fun stage(mark: String?) {
        try {
            val f = File(filesDir, "stage.txt")
            if (mark == null) { if (f.exists()) f.delete() } else f.writeText(mark)
        } catch (e: Throwable) { }
    }

    private fun lastStage(): String? = try {
        val f = File(filesDir, "stage.txt")
        if (f.exists()) f.readText().trim().ifBlank { null } else null
    } catch (e: Throwable) { null }

    /** Where a crash is written so it can be read and copied instead of described. */
    private fun crashFile(): File {
        val dir = File(android.os.Environment.getExternalStorageDirectory(), "Soulmate")
        return try {
            if (!dir.isDirectory) dir.mkdirs()
            val f = File(dir, "crash.txt")
            if (dir.isDirectory && dir.canWrite()) f else File(filesDir, "crash.txt")
        } catch (e: Throwable) {
            File(filesDir, "crash.txt")
        }
    }

    /**
     * Last chance: if anything kills the app, the trace lands in the SoulMind folder, and the next
     * launch shows it as a selectable bubble so it can be read and copied rather than guessed at.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(sw))
                val head = "Soulmate crash\n" + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n\n"
                crashFile().writeText(head + sw.toString().take(20000))
            } catch (t: Throwable) { }
            if (previous != null) previous.uncaughtException(thread, error) else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /**
     * Shows what the last run died on, once. A native kill never reaches the Kotlin handler, but the
     * stage marker it left behind still says where it was, which is the part that narrows it down.
     */
    private fun showLastStage() {
        val st = lastStage() ?: return
        stage(null)
        val tv = TextView(this)
        tv.text = "المرة اللي فاتت التطبيق قفل وهو في: $st"
        tv.setTextColor(dim)
        tv.textSize = 11f
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(10), dp(8), dp(10), dp(8))
        tv.background = round(Color.parseColor("#1B1D20"), 10)
        addNote(tv.text.toString())
    }

    /** Shows the previous crash once, then keeps it as crash.last.txt for later. */
    private fun showLastCrash() {
        showLastStage()
        val f = crashFile()
        if (!f.exists()) return
        val text = try { f.readText() } catch (e: Throwable) { "" }
        try { f.renameTo(File(f.parentFile, "crash.last.txt")) } catch (e: Throwable) { }
        if (text.isBlank()) return
        val tv = TextView(this)
        tv.text = "آخر مرة التطبيق قفل:\n" + text.take(1800)
        tv.setTextColor(dim)
        tv.textSize = 11f
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(10), dp(8), dp(10), dp(8))
        tv.background = round(Color.parseColor("#1B1D20"), 10)
        addNote(tv.text.toString())
    }
    private val tuning by lazy { Tuning(getSharedPreferences("tune", MODE_PRIVATE)) }
    private val nCtx get() = tuning.ctx
    private val maxNew get() = tuning.maxNew
    private val nThreads get() = tuning.threads

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashHandler()
        Engine.nativeInit()
        store = Store(filesDir)
        voice = Voice(filesDir)
        vocaTts = VocaTts(filesDir)
        systemVoice = SystemVoice(this, filesDir)
        secrets = Secrets(this)
        tools = Tools(this)
        autoSpeak = getSharedPreferences("voice", MODE_PRIVATE).getBoolean("auto", false)
        val existing = store.all()
        current = if (existing.isNotEmpty()) existing[0] else newConv()
        buildUi()
        paintSpeakBtn()
        renderChat()
        refreshConversations()
        if (store.badCount > 0) {
            addNote("في ${store.badCount} محادثة قديمة ملفها اتلف ومش قادرة تتقرا — سبناها على جنب ومش هتظهر في القايمة.")
        }
        tools.normalizeTree()
        if (voiceEngine() == "system") Thread { systemVoice.prepare() }.start()
        if (voice.modelsPresent()) Thread { voice.prepare() }.start()
        firstRunStorage()
        probeSystemTts()
        if (modelFile.exists()) loadModel() else askForModel()
        showLastCrash()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** Saves the open conversation. A full disk says so; it never kills the app. */
    private fun saveConv() {
        try {
            store.save(current)
        } catch (e: Throwable) {
            val now = System.currentTimeMillis()
            if (now - saveWarnedAt > 4000) {
                saveWarnedAt = now
                speedLabel.text = "مفيش مساحة كفاية على التليفون — الرسالة دي مش محفوظة"
            }
        }
    }

    /** Tokens for a piece of text, from the model's own tokenizer once it is loaded. */
    private fun tok(s: String): Int {
        if (s.isEmpty()) return 0
        val n = try { Engine.nativeCount(s) } catch (e: Throwable) { -1 }
        return if (n > 0) n else Math.ceil(s.length / 2.4).toInt()
    }

    private fun startForegroundWork() {
        try { startForegroundService(Intent(this, GenService::class.java)) } catch (e: Throwable) { }
    }

    private fun stopForegroundWork() {
        try { stopService(Intent(this, GenService::class.java)) } catch (e: Throwable) { }
    }

    private fun round(color: Int, radius: Int = 16): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radius).toFloat()
        return d
    }

    private fun newConv(): Store.Conv {
        val c = Store.Conv(System.currentTimeMillis().toString(), "محادثة جديدة", System.currentTimeMillis())
        try { store.save(c) } catch (e: Throwable) { }
        if (::tools.isInitialized) tools.resetOnce()
        return c
    }

    // ---------------- UI ----------------

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(bgPage)
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR

        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        root.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // header
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setBackgroundColor(bgHeader)
        header.setPadding(dp(8), dp(10), dp(12), dp(10))
        header.elevation = dp(2).toFloat()

        val menu = TextView(this)
        menu.text = "\u2630"
        menu.textSize = 22f
        menu.setTextColor(ink)
        menu.setPadding(dp(10), dp(4), dp(10), dp(4))
        menu.setOnClickListener { openDrawer() }
        header.addView(menu)

        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        val t = TextView(this)
        t.text = "Soulmate"
        t.setTextColor(ink)
        t.textSize = 16f
        t.setTypeface(null, Typeface.BOLD)
        t.isSingleLine = true
        t.maxLines = 1
        t.ellipsize = TextUtils.TruncateAt.END
        t.setPadding(0, 0, dp(2), 0)
        titles.addView(t)
        modelLabel = TextView(this)
        modelLabel.text = "مفيش موديل"
        modelLabel.setTextColor(dim)
        modelLabel.textSize = 11f
        modelLabel.setSingleLine(true)
        modelLabel.ellipsize = TextUtils.TruncateAt.END
        titles.addView(modelLabel)
        val tlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tlp.marginStart = dp(6)
        header.addView(titles, tlp)

        val live = LinearLayout(this)
        live.orientation = LinearLayout.HORIZONTAL
        live.gravity = Gravity.CENTER_VERTICAL
        dot = View(this)
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(Color.parseColor("#C7CFD6"))
        dot.background = d
        live.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))
        speedLabel = TextView(this)
        speedLabel.text = ""
        speedLabel.setTextColor(dim)
        speedLabel.textSize = 11f
        speedLabel.setPadding(dp(6), 0, 0, 0)
        speedLabel.setSingleLine(true)
        speedLabel.ellipsize = TextUtils.TruncateAt.END
        live.addView(speedLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        speakBtn = TextView(this)
        speakBtn.textSize = 12f
        speakBtn.setSingleLine(true)
        speakBtn.ellipsize = TextUtils.TruncateAt.END
        speakBtn.maxWidth = dp(136)
        speakBtn.setPadding(dp(8), dp(4), dp(8), dp(4))
        speakBtn.setOnClickListener {
            if (voiceEngine() != "system" && !voice.modelsPresent()) { voiceDialog(); return@setOnClickListener }
            autoSpeak = !autoSpeak
            getSharedPreferences("voice", MODE_PRIVATE).edit().putBoolean("auto", autoSpeak).apply()
            if (!autoSpeak) voice.stop()
            paintSpeakBtn()
            renderChat()
        }
        header.addView(speakBtn)

        content.addView(header)
        live.setPadding(dp(16), 0, dp(16), dp(6))
        content.addView(live, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // chat
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.setPadding(dp(12), dp(8), dp(12), dp(12))
        list.clipToPadding = false
        list.itemAnimator = null
        chatAdapter = ChatAdapter()
        list.adapter = chatAdapter
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // input
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setBackgroundColor(bgHeader)
        row.setPadding(dp(10), dp(8), dp(10), dp(10))

        input = EditText(this)
        input.hint = "اكتب هنا"
        input.setTextColor(ink)
        input.setHintTextColor(dim)
        input.textSize = 15f
        input.background = round(Color.parseColor("#17171A"))
        input.setPadding(dp(14), dp(10), dp(14), dp(10))
        input.gravity = Gravity.TOP or Gravity.END
        run {
            val cursor = GradientDrawable()
            cursor.setColor(accent)
            cursor.setSize(dp(2), dp(20))
            input.textCursorDrawable = cursor
        }
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 5
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        action = Button(this)
        action.text = "ابعت"
        action.isAllCaps = false
        action.setTextColor(Color.WHITE)
        action.background = round(accent, 22)
        action.setOnClickListener { if (generating) { stopRequested = true; voice.stop() } else send() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginStart = dp(8)
        row.addView(action, lp)

        content.addView(row)

        // scrim
        scrim = View(this)
        scrim.setBackgroundColor(Color.parseColor("#66000000"))
        scrim.visibility = View.GONE
        scrim.setOnClickListener { closeDrawer() }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // drawer
        drawer = buildDrawer()
        val dlp = FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT)
        dlp.gravity = Gravity.RIGHT
        drawer.layoutParams = dlp
        root.addView(drawer)
        // The drawer is pinned to the right edge, so closed means pushed off to the right.
        // It used to be -width, which dragged it across the screen and parked it half off the
        // left edge: the panel looked open, clipped, and could not be used.
        drawer.post { drawer.translationX = closedDrawerX() }

        setContentView(root)
    }

    private fun buildDrawer(): LinearLayout {
        val d = LinearLayout(this)
        d.orientation = LinearLayout.VERTICAL
        d.setBackgroundColor(bgHeader)
        d.elevation = dp(8).toFloat()
        d.layoutDirection = View.LAYOUT_DIRECTION_RTL
        d.setPadding(dp(12), dp(16), dp(12), dp(12))

        val newBtn = Button(this)
        newBtn.text = "محادثة جديدة"
        newBtn.isAllCaps = false
        newBtn.setTextColor(Color.WHITE)
        newBtn.background = round(accent, 20)
        newBtn.setOnClickListener {
            current = newConv()
            renderChat()
            refreshConversations()
            closeDrawer()
        }
        d.addView(newBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        search = EditText(this)
        search.hint = "بحث في المحادثات"
        search.textSize = 13f
        search.setTextColor(ink)
        search.setHintTextColor(dim)
        search.background = round(Color.parseColor("#17171A"))
        search.setPadding(dp(12), dp(8), dp(12), dp(8))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { refreshConversations() }
            override fun afterTextChanged(s: Editable?) {}
        })
        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.topMargin = dp(10)
        d.addView(search, slp)

        convList = LinearLayout(this)
        convList.orientation = LinearLayout.VERTICAL
        val cv = ScrollView(this)
        cv.addView(convList, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val vlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        vlp.topMargin = dp(6)
        d.addView(cv, vlp)

        d.addView(sectionLabel("الأدوات"))
        addToolSwitch(d, "يفتح تطبيق", listOf(Tools.OPEN_APP))
        addToolSwitch(d, "يقرا ويكتب ملف انت تختاره", listOf(Tools.READ_FILE, Tools.WRITE_FILE))
        addToolSwitch(d, "يشغّل أمر", listOf(Tools.RUN_SHELL))
        addToolSwitch(d, "يطلب من خدمة متصلة", listOf(Tools.HTTP))
        addToolSwitch(d, "يقرا صفحة من الإنترنت", listOf(Tools.WEB_FETCH))
        addToolSwitch(d, "يفتح رابط في المتصفح", listOf(Tools.WEB_OPEN))

        d.addView(sectionLabel("الاتصالات"))
        addConnRow(d, "GitHub")
        addConnRow(d, "المتصفح")

        val settingsBtn = Button(this)
        settingsBtn.text = "الإعدادات"
        settingsBtn.isAllCaps = false
        settingsBtn.setTextColor(ink)
        settingsBtn.background = round(Color.parseColor("#1D1D21"), 18)
        settingsBtn.setOnClickListener { closeDrawer(); openSettings() }
        val sbp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        sbp.topMargin = dp(14)
        d.addView(settingsBtn, sbp)

        return d
    }

    private fun sectionLabel(text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(dim)
        tv.textSize = 11f
        tv.setTypeface(null, Typeface.BOLD)
        tv.setPadding(dp(4), dp(14), dp(4), dp(4))
        return tv
    }

    private fun addToolRow(parent: LinearLayout, name: String) {
        val prefs = getSharedPreferences("tools", MODE_PRIVATE)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        val label = TextView(this)
        label.text = name
        label.setTextColor(ink)
        label.textSize = 14f
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(this)
        sw.isChecked = prefs.getBoolean(name, false)
        sw.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(name, v).apply() }
        row.addView(sw)
        parent.addView(row)
    }

    private fun addToolSwitch(parent: LinearLayout, name: String, ids: List<String>) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        val label = TextView(this)
        label.text = name
        label.setTextColor(ink)
        label.textSize = 13f
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(this)
        sw.isChecked = ids.all { tools.enabled(it) }
        sw.setOnCheckedChangeListener { _, v -> ids.forEach { tools.setEnabled(it, v) } }
        row.addView(sw)
        parent.addView(row)
    }

    private fun addConnRow(parent: LinearLayout, name: String) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(4), dp(6), dp(4), dp(6))
        val label = TextView(this)
        label.text = name
        label.setTextColor(ink)
        label.textSize = 14f
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val st = TextView(this)
        st.text = "مش متوصل"
        st.setTextColor(dim)
        st.textSize = 12f
        row.addView(st)
        parent.addView(row)
    }

    private fun openSettings() {
        val root = FrameLayout(this)
        root.setBackgroundColor(bgPage)

        val scroll = ScrollView(this)
        fun newCol(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val colVoice = newCol()
        val colReply = newCol()
        val colModel = newCol()
        val colConn = newCol()
        val tabCols = listOf(colVoice, colReply, colModel, colConn)
        val tabPrefs = getSharedPreferences("ui", MODE_PRIVATE)
        var settingsTab = tabPrefs.getInt("settings_tab", 0).coerceIn(0, tabCols.size - 1)
        var col = tabCols[settingsTab]

        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.layoutDirection = View.LAYOUT_DIRECTION_RTL
        head.setPadding(dp(16), dp(16), dp(16), 0)
        val title = TextView(this)
        title.text = "الإعدادات"
        title.setTextColor(ink)
        title.textSize = 20f
        title.setTypeface(null, Typeface.BOLD)
        head.addView(title)

        val tabRow = LinearLayout(this)
        tabRow.orientation = LinearLayout.HORIZONTAL
        tabRow.layoutDirection = View.LAYOUT_DIRECTION_RTL
        tabRow.setPadding(0, dp(10), 0, dp(4))
        val tabViews = ArrayList<TextView>()
        for (nm in listOf("صوت", "رد", "موديل", "توصيلات")) {
            val t = TextView(this)
            t.text = nm
            t.textSize = 14f
            t.setPadding(dp(12), dp(7), dp(12), dp(7))
            val tlp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            tlp.marginEnd = dp(6)
            tabRow.addView(t, tlp)
            tabViews.add(t)
        }
        head.addView(tabRow)

        val body = FrameLayout(this)
        for (c in tabCols) body.addView(c, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        fun showTab(i: Int) {
            settingsTab = i
            tabPrefs.edit().putInt("settings_tab", i).apply()
            for (k in tabCols.indices) {
                tabCols[k].visibility = if (k == i) View.VISIBLE else View.GONE
                tabViews[k].setTextColor(if (k == i) accent else dim)
                tabViews[k].setTypeface(null, if (k == i) Typeface.BOLD else Typeface.NORMAL)
            }
            scroll.scrollTo(0, 0)
        }
        for (k in tabViews.indices) tabViews[k].setOnClickListener { showTab(k) }
        showTab(settingsTab)

        // ---- updates: only this app's own releases, and only after the file checks out ----
        colConn.addView(sectionLabel("التحديثات"))
        val updInfo = TextView(this)
        updInfo.text = "النسخة " + Updater.installedVersionName(this)
        updInfo.setTextColor(dim)
        updInfo.textSize = 12f
        updInfo.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val updBtn = TextView(this)
        updBtn.text = "تحقق من التحديث"
        updBtn.setTextColor(accent)
        updBtn.textSize = 14f
        updBtn.setPadding(dp(4), dp(10), dp(4), dp(6))
        updBtn.layoutDirection = View.LAYOUT_DIRECTION_RTL
        updBtn.setOnClickListener { checkForUpdate(updBtn, updInfo) }
        colConn.addView(updBtn)
        colConn.addView(updInfo)

        col.addView(sectionLabel("سطر النظام عند رسالة عربية"))
        val arField = settingsField(lineArabic())
        arField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                sysPrefs().edit().putString("ar2", s?.toString() ?: "").apply()
            }
        })
        col.addView(arField)

        val arReset = TextView(this)
        arReset.text = "استعادة الافتراضي"
        arReset.setTextColor(accent)
        arReset.textSize = 12f
        arReset.setPadding(dp(4), dp(6), dp(4), dp(10))
        arReset.setOnClickListener {
            sysPrefs().edit().putString("ar2", sysArabic).apply()
            arField.setText(sysArabic)
        }
        col.addView(arReset)

        col.addView(sectionLabel("سطر النظام عند رسالة إنجليزية"))
        val enField = settingsField(lineEnglish())
        enField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                sysPrefs().edit().putString("en", s?.toString() ?: "").apply()
            }
        })
        col.addView(enField)

        val enReset = TextView(this)
        enReset.text = "استعادة الافتراضي"
        enReset.setTextColor(accent)
        enReset.textSize = 12f
        enReset.setPadding(dp(4), dp(6), dp(4), dp(10))
        enReset.setOnClickListener {
            sysPrefs().edit().putString("en", sysEnglish).apply()
            enField.setText(sysEnglish)
        }
        col.addView(enReset)

        col = colReply
        col.addView(sectionLabel("أمثلة الرد عند رسالة عربية"))
        val noteAr = TextView(this)
        noteAr.text = "كل مثال سطرين: كلامك في سطر، والرد في السطر اللي بعده، وبينهم سطر فاضي. سيبه فاضي لو مش عايز أمثلة."
        noteAr.setTextColor(dim)
        noteAr.textSize = 11f
        noteAr.setPadding(dp(4), 0, dp(4), dp(6))
        col.addView(noteAr)
        val fieldAr = settingsField(exArabic())
        fieldAr.minLines = 4
        fieldAr.maxLines = 12
        fieldAr.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                sysPrefs().edit().putString("ex_ar3", s?.toString() ?: "").apply()
            }
        })
        col.addView(fieldAr)
        val resetAr = TextView(this)
        resetAr.text = "استعادة الافتراضي"
        resetAr.setTextColor(accent)
        resetAr.textSize = 12f
        resetAr.setPadding(dp(4), dp(6), dp(4), dp(10))
        resetAr.setOnClickListener {
            sysPrefs().edit().putString("ex_ar3", defaultExAr).apply()
            fieldAr.setText(defaultExAr)
        }
        col.addView(resetAr)

        col.addView(sectionLabel("أمثلة الرد عند رسالة إنجليزية"))
        val noteEn = TextView(this)
        noteEn.text = "نفس الشكل: سطرين لكل مثال."
        noteEn.setTextColor(dim)
        noteEn.textSize = 11f
        noteEn.setPadding(dp(4), 0, dp(4), dp(6))
        col.addView(noteEn)
        val fieldEn = settingsField(exEnglish())
        fieldEn.minLines = 4
        fieldEn.maxLines = 12
        fieldEn.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                sysPrefs().edit().putString("ex_en2", s?.toString() ?: "").apply()
            }
        })
        col.addView(fieldEn)
        val resetEn = TextView(this)
        resetEn.text = "استعادة الافتراضي"
        resetEn.setTextColor(accent)
        resetEn.textSize = 12f
        resetEn.setPadding(dp(4), dp(6), dp(4), dp(10))
        resetEn.setOnClickListener {
            sysPrefs().edit().putString("ex_en2", defaultExEn).apply()
            fieldEn.setText(defaultExEn)
        }
        col.addView(resetEn)

        col = colModel
        col.addView(sectionLabel("الموديل"))
        col.addView(infoRow("الملف", modelFile.name))
        col.addView(noteLine("السياق ده أكبر ذاكرة للمحادثة على تليفون ٤ جيجا. أكبر منه يهنج، وأصغر منه تنسى أسرع."))
        col.addView(noteLine("القراءة بتاخد أنوية أقل من الكتابة، عشان الشاشة تفضل سريعة وإنت بتكتب. لو التطبيق سخن، قلّل الأنوية."))
        col.addView(infoRow("تكلفة كل رسالة", promptCostText()))

        col = colReply
        col.addView(sectionLabel("الذاكرة — حقائق بتتقال في أول كل محادثة جديدة"))
        val memField = settingsField(memoryText())
        memField.minLines = 3
        memField.maxLines = 10
        val usage = TextView(this)
        usage.setTextColor(dim)
        usage.textSize = 11f
        usage.setPadding(dp(4), dp(6), dp(4), dp(6))
        usage.text = memoryUsageLine()
        memField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                saveMemory(s?.toString() ?: "")
                usage.text = memoryUsageLine()
            }
        })
        col.addView(memField)
        col.addView(usage)
        col.addView(infoRow("الملف", memoryFile.absolutePath))

        col.addView(sectionLabel("التحكم في الرد"))
        val tuneNote = TextView(this)
        tuneNote.text = "الأرقام دي هي اللي بتحدد شكل الرد. كل واحد جنبه شرحه. لو خبّصت، دوس رجّع الافتراضي."
        tuneNote.setTextColor(dim)
        tuneNote.textSize = 12f
        tuneNote.setPadding(dp(4), dp(2), dp(4), dp(10))
        col.addView(tuneNote)
        for (k in tuning.knobs) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(4), dp(4), dp(4), dp(2))
            val name = TextView(this)
            name.text = k.label
            name.setTextColor(ink)
            name.textSize = 13f
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val field = EditText(this)
            val cur = tuning.get(k)
            field.setText(if (k.whole) cur.toInt().toString() else String.format(Locale.US, "%.2f", cur))
            field.setTextColor(ink)
            field.textSize = 13f
            field.inputType = InputType.TYPE_CLASS_NUMBER or
                (if (k.whole) 0 else InputType.TYPE_NUMBER_FLAG_DECIMAL)
            field.background = round(Color.parseColor("#17171A"), 10)
            field.setPadding(dp(10), dp(6), dp(10), dp(6))
            field.width = dp(78)
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val raw = s?.toString()?.replace(',', '.') ?: return
                    val v = raw.toFloatOrNull() ?: return
                    tuning.set(k, v)
                    if (k.key == "ctx" || k.key == "threads") {
                        // these two only take effect on the next model load
                        modelLabel.text = "هيتطبق بعد إعادة تحميل الموديل"
                    } else {
                        applySampler()
                    }
                }
            })
            row.addView(field)
            col.addView(row)
            val note = TextView(this)
            note.text = k.note
            note.setTextColor(dim)
            note.textSize = 11f
            note.setPadding(dp(4), 0, dp(4), dp(8))
            col.addView(note)
        }
        col.addView(infoRow("الشغال دلوقتي", String.format(
            Locale.US, "عقاب %.2f · نافذة %d · DRY %.2f/%d · حرارة %.2f · ب %d",
            tuning.repeat, tuning.penaltyLastN, tuning.dryMult, tuning.dryLastN, tuning.temp, tuning.topK)))

        val tuneReset = TextView(this)
        tuneReset.text = "رجّع الافتراضي"
        tuneReset.setTextColor(accent)
        tuneReset.textSize = 13f
        tuneReset.setPadding(dp(4), dp(6), dp(4), dp(12))
        tuneReset.setOnClickListener {
            tuning.reset()
            applySampler()
            rebuildDrawer()
        }
        col.addView(tuneReset)

        val reload = TextView(this)
        reload.text = "إعادة تحميل الموديل (لازم بعد تغيير حجم السياق أو الأنوية)"
        reload.setTextColor(accent)
        reload.textSize = 12f
        reload.setPadding(dp(4), 0, dp(4), dp(12))
        reload.setOnClickListener { loadModel() }
        col.addView(reload)

        col.addView(sectionLabel("الذاكرة"))
        val mem = TextView(this)
        mem.text = "كل رسالة بتتبعت معاها المحادثة كلها اللي في الشات ده، فالرد بيفتكر اللي قلته في نفس المحادثة. لما تعمل محادثة جديدة، بيبدأ من غير أي حاجة قديمة."
        mem.setTextColor(dim)
        mem.textSize = 13f
        mem.setPadding(dp(4), dp(4), dp(4), dp(16))
        col.addView(mem)

        col = colConn
        col.addView(sectionLabel("توصيل خدمات"))
        col.addView(noteLine("المفاتيح بتتخزن مشفّرة جوه التليفون، ومش بتظهر تاني بعد ما تحفظها."))
        connList(col)

        col.addView(sectionLabel("الأدوات"))
        val folderNow = tools.shownPath()
        col.addView(infoRow("الفولدر المسموح", if (folderNow.isEmpty()) "مفيش" else folderNow))
        if (folderNow.isEmpty()) {
            col.addView(noteLine("مفيش فولدر شغال دلوقتي — يا إما مش موجود يا إما الإذن مرفوض. دوس «رجّع الفولدر الافتراضي» تحت، أو «اختار فولدر» لو عايز فولدر تاني."))
        }
        val engineNow = voiceEngine()
        val engineLine = when (engineNow) {
            "system" -> if (systemVoice.ready) "صوت تليفونك · ${systemVoice.voiceTag}" else "صوت تليفونك"
            else -> "Supertonic 3 · speaker ${Voice.SID} · ${voice.lastRate} هرتز"
        }
        col.addView(infoRow("الصوت المستخدم", engineLine))
        val group = RadioGroup(this)
        group.orientation = RadioGroup.VERTICAL
        group.setPadding(dp(4), dp(2), dp(4), dp(2))
        // Everything from here to the folder picker is the voice, so it belongs to صوت.
        col = colVoice
        col.addView(sectionLabel("الصوت"))
        val engineKeys = listOf("voca", "system", "supertonic")
        val engineNames = listOf(
            "تايني فوكا (مصري)",
            "صوت تليفونك المصري",
            "Supertonic 3"
        )
        val engineStates = listOf(
            if (vocaTts.modelsPresent()) "متاح" else "محتاج ملف الموديل",
            if (systemVoice.ready) "متاح · ${systemVoice.voiceTag}" else if (systemVoice.failed != null) "مش شغال" else "بيتفحص",
            if (voice.modelsPresent()) "متاح" else "محتاج تنزيل"
        )
        val currentEngine = voiceEngine()
        for ((i, k) in engineKeys.withIndex()) {
            val rb = RadioButton(this)
            rb.text = engineNames[i] + "  ·  " + engineStates[i]
            rb.setTextColor(ink)
            rb.textSize = 13f
            rb.isEnabled = true
            rb.isChecked = k == currentEngine
            rb.setPadding(dp(2), dp(6), dp(2), dp(6))
            rb.setOnClickListener {
                voicePrefs().edit().putString("engine", k).apply()
                voice.stop()
                systemVoice.stop()
                if (k == "system") Thread { systemVoice.prepare(); runOnUiThread { rebuildDrawer() } }.start()
                if (k == "supertonic" && !voice.modelsPresent()) voiceDialog()
            }
            group.addView(rb)
        }
        col.addView(group)
        col.addView(noteLine("دوس على الصوت اللي تحبه وخلاص. صوت تليفونك أسرع ومش بينزّل حاجة، وSupertonic بيشتغل على أي تليفون."))

        // tiny-voca ships no model in the APK: one file, downloaded once, kept in the app folder.
        val vocaState = TextView(this)
        vocaState.setTextColor(dim)
        vocaState.textSize = 11f
        vocaState.setPadding(dp(4), dp(2), dp(4), dp(6))
        fun paintVoca() {
            vocaState.text = if (vocaTts.modelsPresent())
                "تايني فوكا: الموديل موجود · ٢٧ م.ب"
            else
                "تايني فوكا: الموديل مش منزّل · ٢٧ م.ب، مرة واحدة"
        }
        paintVoca()
        val vocaBtn = TextView(this)
        vocaBtn.text = if (vocaTts.modelsPresent()) "الموديل جاهز" else "نزّل موديل تايني فوكا (٢٧ م.ب)"
        vocaBtn.setTextColor(if (vocaTts.modelsPresent()) dim else accent)
        vocaBtn.textSize = 13f
        vocaBtn.setPadding(dp(4), dp(6), dp(4), dp(10))
        vocaBtn.setOnClickListener {
            if (vocaTts.modelsPresent()) { speedLabel.text = "الموديل موجود خلاص"; return@setOnClickListener }
            vocaBtn.text = "بنزّل… 0%"
            speedLabel.text = "بنزّل موديل تايني فوكا… 0%"
            Thread {
                val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { null }
                val assets = "https://github.com/soul-technologies/MindApp/releases/download/soulmate-" + (ver ?: "1.0") + "/"
                // The data tree first: a model without eSpeak data cannot say a word.
                val dataErr = vocaTts.provisionEspeak(assets) { pct ->
                    runOnUiThread {
                        vocaBtn.text = "بنزّل بيانات الصوت… $pct%"
                        speedLabel.text = "بنزّل بيانات الصوت… $pct%"
                    }
                }
                val err = if (dataErr != null) dataErr else vocaTts.download { pct ->
                    runOnUiThread {
                        vocaBtn.text = "بنزّل الموديل… $pct%"
                        speedLabel.text = "بنزّل الموديل… $pct%"
                    }
                }
                runOnUiThread {
                    paintVoca()
                    vocaBtn.text = if (vocaTts.modelsPresent()) "الموديل جاهز" else "نزّل موديل تايني فوكا (٢٧ م.ب)"
                    vocaBtn.setTextColor(if (vocaTts.modelsPresent()) dim else accent)
                    speedLabel.text = if (err == null) "الموديل نزل — دوس «اسمع عينة»" else err
                }
            }.start()
        }
        col.addView(vocaBtn)
        col.addView(vocaState)
        col.addView(noteLine("الموديل من صاحبه على Hugging Face، رخصة Apache-2.0. بينزل مرة واحدة وبيفضل في فولدر التطبيق."))
        val sysState = when {
            voiceEngine() != "system" -> "مش مختار"
            systemVoice.ready -> "شغال · ${systemVoice.voiceTag} · ${systemVoice.rate} هرتز"
            systemVoice.failed != null -> "مش شغال (${systemVoice.failed})"
            else -> "بيسأل المحرك…"
        }
        col.addView(infoRow("حالة صوت النظام", sysState))

        val sampleState = TextView(this)
        sampleState.text = ""
        sampleState.setTextColor(dim)
        sampleState.textSize = 11f
        sampleState.setPadding(dp(4), dp(2), dp(4), dp(6))
        val sampleBtn = TextView(this)
        sampleBtn.text = "اسمع عينة"
        sampleBtn.setTextColor(accent)
        sampleBtn.textSize = 13f
        sampleBtn.setPadding(dp(4), dp(6), dp(4), dp(4))
        sampleBtn.setOnClickListener {
            val line = "إزيك يا أحمد، أنا سول ميت. النهاردة الجو حلو، تحب نعمل إيه؟"
            sampleState.text = "بيتكلم…"
            Thread {
                if (voiceEngine() == "voca") {
                    val err = vocaTts.speak(line)
                    runOnUiThread {
                        sampleState.text = if (err == null)
                            "تايني فوكا · 24000 هرتز · espeak + القواعد + الموديل"
                        else "تايني فوكا: $err"
                    }
                    return@Thread
                }
                val wantSystem = voiceEngine() == "system"
                if (!wantSystem && !voice.modelsPresent()) {
                    runOnUiThread { sampleState.text = "الصوت ده مش منزّل — نزّله من «نزّل الصوت» الأول" }
                    return@Thread
                }
                val useSystem = wantSystem && systemVoice.prepare()
                try {
                    if (useSystem) systemVoice.speak(line) else voice.speak(line)
                } catch (e: Throwable) {
                    runOnUiThread { sampleState.text = "مش قادر يتكلم: ${e.message}" }
                    return@Thread
                }
                val which = if (useSystem)
                    "النظام · ${systemVoice.voiceTag} · ${systemVoice.rate} هرتز"
                else if (voice.lastRate <= 0)
                    "مفيش صوت طالع — Supertonic مش شغال على التليفون ده"
                else
                    "Supertonic · speaker ${Voice.SID} · ${voice.lastRate} هرتز"
                runOnUiThread { sampleState.text = "اللي اتكلم: $which" }
            }.start()
        }
        col.addView(sampleBtn)
        col.addView(sampleState)
        col.addView(infoRow("صوت النظام", ttsProbe))
        col.addView(noteLine("السطر اللي فوق قراءة بس: بيقول لنا إذا كان في تليفونك صوت مصري من نظام أندرويد نفسه ولا لأ. التطبيق مش بيتكلم بيه."))
        // Storage and the folder live with the tools, not with the voice.
        col = colConn
        val pick = TextView(this)
        pick.text = "اختار فولدر"
        pick.setTextColor(accent)
        pick.textSize = 13f
        pick.setPadding(dp(4), dp(4), dp(4), dp(10))
        pick.setOnClickListener {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try { startActivityForResult(i, 43) } catch (e: Exception) { }
        }
        col.addView(pick)

        val defPick = TextView(this)
        defPick.text = "رجّع الفولدر الافتراضي (SoulMind)"
        defPick.setTextColor(accent)
        defPick.textSize = 13f
        defPick.setPadding(dp(4), dp(4), dp(4), dp(10))
        defPick.setOnClickListener {
            tools.clearTree()
            val made = tools.ensureDefault()
            if (!made) speedLabel.text = "مش قادر أعمل فولدر SoulMind — محتاج إذن التخزين"
            rebuildDrawer()
        }
        col.addView(defPick)
        col.addView(noteLine("الفولدر ده بتقدر تفتحه من أي مدير ملفات وتنسخ فيه من أي مكان. الأدوات بتقرا وتكتب جواه بس."))

        val always = tools.alwaysList()
        if (always.isNotEmpty()) {
            col.addView(sectionLabel("مسموح دايماً — اضغط عشان تلغي"))
            for (k in always) {
                val t = TextView(this)
                t.text = (if (k.startsWith("s:")) "أمر: " else "مسار: ") + k.substring(2)
                t.setTextColor(dim)
                t.textSize = 12f
                t.setPadding(dp(4), dp(6), dp(4), dp(6))
                t.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setMessage("تلغي السماح ده؟")
                        .setPositiveButton("الغي") { _, _ -> tools.revoke(k); (t.parent as? ViewGroup)?.removeView(t) }
                        .setNegativeButton("لأ", null)
                        .show()
                }
                col.addView(t)
            }
        }

        col.addView(sectionLabel("سجل الأوامر"))
        val logView = TextView(this)
        logView.text = tools.logText().ifEmpty { "مفيش حاجة لسه" }
        logView.setTextColor(dim)
        logView.textSize = 11f
        logView.setPadding(dp(4), dp(4), dp(4), dp(6))
        col.addView(logView)
        val clear = TextView(this)
        clear.text = "امسح السجل"
        clear.setTextColor(accent)
        clear.textSize = 12f
        clear.setPadding(dp(4), dp(4), dp(4), dp(12))
        clear.setOnClickListener { tools.clearLog(); logView.text = "مفيش حاجة لسه" }
        col.addView(clear)

        val close = Button(this)
        close.text = "تمام"
        close.isAllCaps = false
        close.setTextColor(Color.WHITE)
        close.background = round(accent, 20)

        val foot = LinearLayout(this)
        foot.layoutDirection = View.LAYOUT_DIRECTION_RTL
        foot.setPadding(dp(16), dp(6), dp(16), dp(12))
        foot.addView(close, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        page.layoutDirection = View.LAYOUT_DIRECTION_RTL
        page.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        page.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addContentView(root, lp)
        close.setOnClickListener { (root.parent as? ViewGroup)?.removeView(root) }
    }


    /**
     * One update path: find this app's own newest release, download it, check that the file really
     * is a newer build of this package signed with this key, and only then hand it to the system.
     */
    private fun checkForUpdate(button: TextView, info: TextView) {
        button.isEnabled = false
        info.text = "بدور على تحديث…"
        Thread {
            try {
                val staged = Updater.stagedApk(this)
                if (staged.isFile) {
                    val issue = Updater.verify(this, staged)
                    if (issue == null) {
                        runOnUiThread { promptUpdateInstall(staged, button, info) }
                    } else {
                        staged.delete()
                        runOnUiThread { info.text = issue; button.isEnabled = true }
                    }
                    return@Thread
                }
                val release = Updater.latest()
                if (release == null) {
                    runOnUiThread { info.text = "مفيش تحديث متاح"; button.isEnabled = true }
                    return@Thread
                }
                if (!Updater.newer(release.version, Updater.installedVersionName(this))) {
                    runOnUiThread { info.text = "انت على أحدث نسخة (" + release.version + ")"; button.isEnabled = true }
                    return@Thread
                }
                runOnUiThread { info.text = "بنزّل " + release.version + "… 0%" }
                val fetched = Updater.fetch(this, release) { pct ->
                    runOnUiThread { info.text = "بنزّل " + release.version + "… " + pct + "%" }
                }
                fetched.onSuccess { apk ->
                    runOnUiThread { promptUpdateInstall(apk, button, info) }
                }.onFailure { e ->
                    runOnUiThread { info.text = "التحديث ما تمش: " + (e.message ?: "خطأ"); button.isEnabled = true }
                }
            } catch (e: Exception) {
                runOnUiThread { info.text = "التحديث ما تمش: " + (e.message ?: "خطأ"); button.isEnabled = true }
            }
        }.start()
    }

    private fun promptUpdateInstall(apk: File, button: TextView, info: TextView) {
        button.isEnabled = true
        if (isFinishing || isDestroyed) return
        try {
            if (!Updater.canInstall(this)) {
                button.text = "كمّل تسطيب التحديث"
                info.text = "اسمح لسولميت بتسطيب التطبيقات، ارجع واضغط «كمّل تسطيب التحديث»."
                AlertDialog.Builder(this)
                    .setMessage(info.text)
                    .setPositiveButton("افتح إعدادات أندرويد") { _, _ ->
                        try { Updater.openInstallSettings(this) }
                        catch (e: Exception) { info.text = "مش قادر أفتح إعدادات التسطيب" }
                    }
                    .setNegativeButton("بعدين", null)
                    .show()
            } else {
                Updater.install(this, apk)
                button.text = "كمّل تسطيب التحديث"
                info.text = "أكد التسطيب من شاشة أندرويد."
            }
        } catch (e: Exception) {
            info.text = "مش قادر أفتح شاشة التسطيب: " + (e.message ?: "خطأ")
        }
    }

    private fun settingsField(text: String): EditText {
        val e = EditText(this)
        e.setText(text)
        e.setTextColor(ink)
        e.textSize = 13f
        e.background = round(Color.parseColor("#17171A"), 12)
        e.setPadding(dp(12), dp(10), dp(12), dp(10))
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        e.minLines = 2
        e.maxLines = 4
        run {
            val cursor = GradientDrawable()
            cursor.setColor(accent)
            cursor.setSize(dp(2), dp(18))
            e.textCursorDrawable = cursor
        }
        return e
    }

    private fun infoRow(label: String, value: String): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(dp(4), dp(6), dp(4), dp(6))
        val l = TextView(this)
        l.text = label
        l.setTextColor(dim)
        l.textSize = 13f
        row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = TextView(this)
        v.text = value
        v.setTextColor(ink)
        v.textSize = 13f
        row.addView(v)
        return row
    }

    /** Where the drawer rests when closed: fully off the edge it is pinned to. */
    private fun closedDrawerX(): Float {
        val w = if (drawer.width > 0) drawer.width else dp(300)
        return w.toFloat()
    }

    private fun openDrawer() {
        scrim.visibility = View.VISIBLE
        drawer.animate().translationX(0f).setDuration(220).start()
    }

    private fun closeDrawer() {
        scrim.visibility = View.GONE
        drawer.animate().translationX(closedDrawerX()).setDuration(200).start()
    }

    /** Back closes the drawer before it leaves the screen. */
    override fun onBackPressed() {
        if (drawer.translationX < closedDrawerX() - 1f) { closeDrawer(); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun refreshConversations() {
        convList.removeAllViews()
        val q = search.text.toString().trim()
        val all = store.all()
        for (c in all) {
            if (q.isNotEmpty()) {
                val hit = c.title.contains(q, true) || c.msgs.any { it.text.contains(q, true) }
                if (!hit) continue
            }
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(dp(8), dp(8), dp(8), dp(8))
            val title = TextView(this)
            title.text = c.title
            title.setTextColor(ink)
            title.textSize = 14f
            title.maxLines = 1
            row.addView(title)
            val date = TextView(this)
            date.text = SimpleDateFormat("d MMM yyyy · HH:mm", Locale("ar")).format(Date(c.date))
            date.setTextColor(dim)
            date.textSize = 11f
            row.addView(date)
            if (c.id == current.id) row.setBackgroundColor(Color.parseColor("#322A20"))
            row.setOnClickListener {
                current = c
                tools.resetOnce()
                renderChat()
                refreshConversations()
                closeDrawer()
            }
            row.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage("تحذف المحادثة دي؟")
                    .setPositiveButton("احذف") { _, _ ->
                        store.delete(c.id)
                        if (c.id == current.id) current = newConv()
                        renderChat()
                        refreshConversations()
                    }
                    .setNegativeButton("لأ", null)
                    .show()
                true
            }
            convList.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (convList.childCount == 0) {
            val empty = TextView(this)
            empty.text = "مفيش محادثات"
            empty.setTextColor(dim)
            empty.textSize = 12f
            empty.setPadding(dp(8), dp(8), dp(8), dp(8))
            convList.addView(empty)
        }
    }

    // ---------------- chat list ----------------
    // One row per thing on screen. The list recycles its views, so a conversation of hundreds of
    // messages builds only the handful that fit on the screen instead of every message at once.

    private val TYPE_MSG = 0
    private val TYPE_NOTE = 1
    private val TYPE_RETRY = 2
    private val TYPE_EXTRA = 3

    private sealed class Row {
        class Msg(val index: Int) : Row()
        class Note(val text: String) : Row()
        class Draft(var text: String) : Row()
        class Extra(val view: View) : Row()
        object Retry : Row()
    }

    private inner class MsgHolder(
        root: LinearLayout, val tv: TextView, val quoteRow: LinearLayout,
        val quoteText: TextView, val ctl: TextView
    ) : RecyclerView.ViewHolder(root)

    private inner class NoteHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
    private inner class ExtraHolder(val box: FrameLayout) : RecyclerView.ViewHolder(box)
    private inner class RetryHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)

    private inner class ChatAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemCount(): Int = chatRows.size

        override fun getItemViewType(position: Int): Int = when (chatRows.getOrNull(position)) {
            is Row.Msg, is Row.Draft -> TYPE_MSG
            is Row.Note -> TYPE_NOTE
            is Row.Extra -> TYPE_EXTRA
            else -> TYPE_RETRY
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                TYPE_MSG -> newBubbleHolder()
                TYPE_NOTE -> NoteHolder(noteLine(""))
                TYPE_EXTRA -> ExtraHolder(FrameLayout(this@MainActivity))
                else -> RetryHolder(newRetryView())
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = chatRows.getOrNull(position) ?: return
            when (holder) {
                is MsgHolder -> bindBubble(holder, row)
                is NoteHolder -> if (row is Row.Note) holder.tv.text = row.text
                is ExtraHolder -> if (row is Row.Extra) {
                    val v = row.view
                    (v.parent as? ViewGroup)?.removeView(v)
                    holder.box.addView(v, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                else -> Unit
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is MsgHolder) {
                if (holder.ctl === speakingCtl) speakingCtl = null
                if (holder.ctl === streamCtl) streamCtl = null
            }
            super.onViewRecycled(holder)
        }
    }

    /** The bubble, its quote strip and its speak button, built once and then reused. */
    private fun newBubbleHolder(): MsgHolder {
        val tv = TextView(this)
        tv.setTextColor(ink)
        tv.textSize = 15f
        tv.setTextIsSelectable(false)
        tv.setPadding(0, 0, 0, 0)
        tv.background = null

        val bubble = LinearLayout(this)
        bubble.orientation = LinearLayout.VERTICAL
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10))

        // The quote lives inside the bubble it belongs to, so it cannot read as belonging to the
        // message above it. One rounded shape, the quote inset at the top.
        val qRow = LinearLayout(this)
        qRow.orientation = LinearLayout.HORIZONTAL
        qRow.background = round(Color.parseColor("#1B1D20"), 8)
        val bar = View(this)
        bar.setBackgroundColor(accent)
        qRow.addView(bar, LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT))
        val q = TextView(this)
        q.setTextColor(dim)
        q.textSize = 12f
        q.maxLines = 2
        q.ellipsize = TextUtils.TruncateAt.END
        q.setPadding(dp(9), dp(6), dp(9), dp(6))
        qRow.addView(q, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bubble.addView(qRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        bubble.addView(tv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.BOTTOM
        row.addView(bubble)

        val sp = TextView(this)
        sp.textSize = 12f
        sp.setPadding(dp(9), dp(5), dp(9), dp(5))
        sp.background = round(Color.parseColor("#1E2125"), 9)
        row.addView(sp)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return MsgHolder(root, tv, qRow, q, sp)
    }

    private fun bindBubble(h: MsgHolder, row: Row) {
        val fromUser: Boolean
        val text: String
        val quote: String?
        val msgIndex: Int
        when (row) {
            is Row.Msg -> {
                val m = current.msgs.getOrNull(row.index) ?: run { h.tv.text = ""; return }
                fromUser = m.role == "user"
                text = m.text
                quote = m.quote
                msgIndex = row.index
            }
            is Row.Draft -> {
                fromUser = false
                text = row.text
                quote = null
                msgIndex = -1
            }
            else -> return
        }
        h.tv.text = text
        if (msgIndex >= 0) h.tv.setOnLongClickListener { messageSheet(msgIndex); true }
        else h.tv.setOnLongClickListener(null)

        val hasQuote = !quote.isNullOrBlank()
        h.quoteRow.visibility = if (hasQuote) View.VISIBLE else View.GONE
        if (hasQuote) {
            h.quoteText.text = quote
            h.quoteRow.setOnClickListener { quote?.let { jumpToQuote(it) } }
        } else {
            h.quoteText.text = ""
            h.quoteRow.setOnClickListener(null)
        }

        val bubble = h.tv.parent as LinearLayout
        bubble.background = round(if (fromUser) bubbleUser else bubbleModel)
        bubble.layoutParams = LinearLayout.LayoutParams(
            if (fromUser) ViewGroup.LayoutParams.WRAP_CONTENT else 0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (fromUser) 0f else 1f
        )
        val inner = bubble.parent as LinearLayout
        inner.gravity = (if (fromUser) Gravity.END else Gravity.START) or Gravity.BOTTOM
        (h.itemView.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.topMargin = dp(8)
            h.itemView.layoutParams = it
        }

        if (fromUser) {
            h.ctl.visibility = View.GONE
            h.ctl.setOnClickListener(null)
        } else {
            h.ctl.visibility = View.VISIBLE
            h.ctl.setOnClickListener {
                if (h.ctl === speakingCtl) voice.stop() else speak(h.tv.text.toString(), h.ctl)
            }
            if (h.ctl === speakingCtl) {
                paintCtl(h.ctl)
            } else {
                h.ctl.text = "\u25B6 اسمع"
                h.ctl.setTextColor(dim)
            }
            if (row is Row.Draft) streamCtl = h.ctl
        }
    }

    private fun newRetryView(): TextView {
        val t = TextView(this)
        t.text = "جرّب تاني"
        t.setTextColor(accent)
        t.textSize = 12f
        t.setPadding(dp(14), dp(4), dp(14), dp(12))
        t.setOnClickListener {
            if (generating) { speedLabel.text = "استنى الرد يخلص"; return@setOnClickListener }
            if (current.msgs.isNotEmpty() && current.msgs.last().role == "assistant") {
                current.msgs.removeAt(current.msgs.size - 1)
                saveConv()
            }
            renderChat()
            startGeneration()
        }
        return t
    }

    private fun renderChat() {
        draft = null
        streamCtl = null
        chatRows.clear()
        for (i in current.msgs.indices) chatRows.add(Row.Msg(i))
        if (current.msgs.isNotEmpty() && current.msgs.last().role == "assistant") chatRows.add(Row.Retry)
        chatAdapter?.notifyDataSetChanged()
        list.post { scrollToBottom() }
    }

    /** A line at the end of the conversation: crash notes and warnings. */
    private fun addNote(text: String) {
        chatRows.add(Row.Note(text))
        chatAdapter?.notifyItemInserted(chatRows.size - 1)
        list.post { scrollToBottom() }
    }

    /** Under the last answer: throws it away and asks the model again. */
    private fun addRetryRow() {
        if (current.msgs.isEmpty() || current.msgs.last().role != "assistant") return
        if (chatRows.lastOrNull() is Row.Retry) return
        chatRows.add(Row.Retry)
        chatAdapter?.notifyItemInserted(chatRows.size - 1)
    }

    /** A new message from him, or the placeholder the answer streams into. */
    private fun addMsgRow(index: Int) {
        val at = if (chatRows.lastOrNull() is Row.Retry) chatRows.size - 1 else chatRows.size
        chatRows.add(at, Row.Msg(index))
        chatAdapter?.notifyItemInserted(at)
        list.post { scrollToBottom() }
    }

    private fun beginDraft(): Row.Draft {
        val d = Row.Draft("…")
        draft = d
        val at = if (chatRows.lastOrNull() is Row.Retry) chatRows.size - 1 else chatRows.size
        chatRows.add(at, d)
        chatAdapter?.notifyItemInserted(at)
        list.post { scrollToBottom() }
        return d
    }

    /** Streaming text goes straight into the bound row, so nothing else on screen is rebuilt. */
    private fun setDraft(text: String) {
        val d = draft ?: return
        setDraftText(d, text)
    }

    private fun setDraftText(d: Row.Draft, text: String) {
        d.text = text
        val pos = chatRows.indexOfFirst { it === d }
        if (pos < 0) return
        val vh = list.findViewHolderForAdapterPosition(pos)
        if (vh is MsgHolder) vh.tv.text = text else chatAdapter?.notifyItemChanged(pos)
    }

    private fun insertNoteBeforeRetry(text: String) {
        val at = if (chatRows.lastOrNull() is Row.Retry) chatRows.size - 1 else chatRows.size
        chatRows.add(at, Row.Note(text))
        chatAdapter?.notifyItemInserted(at)
    }

    private fun scrollToBottom() {
        val n = chatAdapter?.itemCount ?: 0
        if (n <= 0) return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        lm.scrollToPositionWithOffset(n - 1, 0)
        list.post { list.scrollBy(0, 1_000_000) }
    }

    private fun atBottom(): Boolean {
        val n = chatAdapter?.itemCount ?: return true
        if (n == 0) return true
        val lm = list.layoutManager as? LinearLayoutManager ?: return true
        if (lm.findLastVisibleItemPosition() < n - 1) return false
        val vh = list.findViewHolderForLayoutPosition(n - 1) ?: return true
        return vh.itemView.bottom - list.paddingBottom <= list.height + dp(24)
    }

    /** Follows the answer only when he is already reading the bottom of the chat. */
    private fun stick() { if (atBottom()) list.post { scrollToBottom() } }

    private fun noteLine(text: String): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextColor(dim)
        t.textSize = 11f
        t.setPadding(dp(4), 0, dp(4), dp(8))
        return t
    }

    private fun paintSpeakBtn() {
        if (!::speakBtn.isInitialized) return
        val engine = voiceEngine()
        val ready = when (engine) {
            "system" -> true
            "voca" -> vocaTts.modelsPresent()
            else -> voice.modelsPresent()
        }
        if (!ready) {
            speakBtn.text = if (engine == "voca") "موديل تايني فوكا مش منزّل" else "الصوت مش منزّل"
            speakBtn.setTextColor(dim)
            return
        }
        speakBtn.text = if (autoSpeak) "بيتكلم لوحده: مفتوح" else "بيتكلم لوحده: مقفول — بيتكلم بس لما تدوس ▶"
        speakBtn.setTextColor(if (autoSpeak) accent else dim)
    }

    // ---------------- voice files ----------------

    private fun voiceDialog() {
        val dlg = AlertDialog.Builder(this)
        dlg.setTitle("الصوت مش منزّل")
        dlg.setMessage("التطبيق بيشتغل عادي من غير صوت. الصوت محتاج ٧ ملفات، حوالي ١٣٩ م.ب، بتنزل مرة واحدة وبتبقى محفوظة في فولدر التطبيق.\n\nتنزّلها من النت، أو تختار فولدر فيه الملفات السبعة لو نزّلتها بنفسك.")
        dlg.setPositiveButton("نزّل من النت") { _, _ -> downloadVoice() }
        dlg.setNeutralButton("من الموبايل") { _, _ -> pickVoiceFolder() }
        dlg.setNegativeButton("بعدين", null)
        dlg.show()
    }

    private fun downloadVoice() {
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { null }
        if (ver == null) { speedLabel.text = "مش عارف نسخة التطبيق"; return }
        val base = "https://github.com/soul-technologies/MindApp/releases/download/soulmate-" + ver + "/"
        speedLabel.text = "بنزّل الصوت… 0%"
        Thread {
            val err = voice.download(base) { pct ->
                runOnUiThread { speedLabel.text = "بنزّل الصوت… $pct%" }
            }
            runOnUiThread {
                if (err == null && voice.modelsPresent()) {
                    speedLabel.text = "الصوت جاهز"
                } else {
                    speedLabel.text = "الصوت مش نزل: " + (err ?: "ملفات ناقصة")
                }
                paintSpeakBtn()
                renderChat()
            }
        }.start()
    }

    private fun pickVoiceFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            startActivityForResult(i, 44)
        } catch (e: Exception) {
            speedLabel.text = "مفيش مدير ملفات"
        }
    }

    private fun copyVoiceFrom(tree: android.net.Uri) {
        speedLabel.text = "بدور على الملفات…"
        Thread {
            var copied = 0
            try {
                val kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree, android.provider.DocumentsContract.getTreeDocumentId(tree)
                )
                contentResolver.query(
                    kids,
                    arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ), null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val name = c.getString(1) ?: continue
                        if (name !in Voice.NAMES) continue
                        val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        contentResolver.openInputStream(doc)?.use { ins ->
                            voice.fileFor(name).outputStream().use { outs -> ins.copyTo(outs, 1 shl 20) }
                        }
                        copied++
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { speedLabel.text = "فشل النسخ: " + (e.message ?: "") }
                return@Thread
            }
            runOnUiThread {
                if (voice.modelsPresent()) speedLabel.text = "الصوت جاهز"
                else speedLabel.text = "ناقص ملفات — لقيت $copied من ٧"
                paintSpeakBtn()
                renderChat()
            }
        }.start()
    }

    private fun paintCtl(ctl: TextView) {
        val speaking = ctl === speakingCtl
        when {
            speaking && voiceLoading -> { ctl.text = "…"; ctl.setTextColor(accent) }
            speaking -> { ctl.text = "قف"; ctl.setTextColor(accent) }
            else -> { ctl.text = "\u25B6 اسمع"; ctl.setTextColor(dim) }
        }
        ctl.visibility = View.VISIBLE
    }

    /** Long-press on a bubble: remove the message from the conversation and from what the model sees. */
    /** Long-press on any message: copy, reply, delete, or select part of the text. */
    /**
     * The long-press sheet, as a card over the dimmed chat rather than a system dialog: نسخ، رد،
     * اسمع الرد تاني، اختار جزء من النص، حذف (in red), then إلغاء.
     */
    private fun messageSheet(index: Int) {
        if (index < 0 || index >= current.msgs.size) return
        val msg = current.msgs[index]
        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(Color.parseColor("#6B040506"))
        overlay.isClickable = true
        overlay.setOnClickListener { (overlay.parent as? ViewGroup)?.removeView(overlay) }

        fun close() { (overlay.parent as? ViewGroup)?.removeView(overlay) }

        fun row(text: String, color: Int, onTap: () -> Unit): TextView {
            val t = TextView(this)
            t.text = text
            t.setTextColor(color)
            t.textSize = 15f
            t.setPadding(dp(18), dp(15), dp(18), dp(15))
            t.layoutDirection = View.LAYOUT_DIRECTION_RTL
            t.setOnClickListener { close(); onTap() }
            return t
        }

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.layoutDirection = View.LAYOUT_DIRECTION_RTL
        card.background = round(Color.parseColor("#1C1F23"), 18)
        card.addView(row("نسخ", ink) { copyMessage(msg.text) })
        card.addView(row("رد", ink) { startReply(msg.text) })
        if (msg.role != "user") {
            card.addView(row("اسمع الرد تاني", ink) { speak(msg.text) })
        }
        card.addView(row("اختار جزء من النص", ink) {
            // Selection is off by default so a long press opens this sheet; here he asks for it.
            val tv = bubbleViewAt(index)
            tv?.setTextIsSelectable(true)
            tv?.requestFocus()
            speedLabel.text = "دوس مطوّل على الكلام عشان تحدد جزء"
        })
        card.addView(row("حذف", Color.parseColor("#E3705F")) { askDelete(index) })

        val cancel = TextView(this)
        cancel.text = "إلغاء"
        cancel.setTextColor(dim)
        cancel.textSize = 15f
        cancel.gravity = Gravity.CENTER
        cancel.setPadding(dp(18), dp(15), dp(18), dp(15))
        cancel.background = round(Color.parseColor("#1C1F23"), 18)
        cancel.setOnClickListener { close() }

        val stack = LinearLayout(this)
        stack.orientation = LinearLayout.VERTICAL
        stack.layoutDirection = View.LAYOUT_DIRECTION_RTL
        stack.addView(card, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        stack.addView(cancel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        overlay.addView(stack, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
            setMargins(dp(8), dp(8), dp(8), dp(8))
        })
        addContentView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun copyMessage(text: String) {
        try {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Soulmate", text))
            speedLabel.text = "اتنسخ"
        } catch (e: Throwable) {
            speedLabel.text = "مش قادر أنسخ"
        }
    }

    private fun startReply(quoted: String) {
        replyTo = quoted
        val short = if (quoted.length > 40) quoted.substring(0, 40) + "…" else quoted
        input.hint = "رد على: $short"
        input.requestFocus()
    }

    /** Every bubble keeps its message index, so the sheet and the jump can find it again. */
    private val bubbleOf = HashMap<Int, TextView>()

    private fun bubbleViewAt(index: Int): TextView? {
        val pos = chatRows.indexOfFirst { it is Row.Msg && it.index == index }
        if (pos < 0) return null
        return (list.findViewHolderForAdapterPosition(pos) as? MsgHolder)?.tv
    }

    private fun jumpToQuote(quoted: String) {
        val at = current.msgs.indexOfFirst { it.text == quoted }
        if (at < 0) return
        val pos = chatRows.indexOfFirst { it is Row.Msg && it.index == at }
        if (pos < 0) return
        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, dp(8))
        list.post {
            val vh = list.findViewHolderForAdapterPosition(pos) ?: return@post
            val v = vh.itemView
            v.alpha = 0.55f
            v.animate().alpha(1f).setDuration(600).start()
        }
    }

    private fun askDelete(index: Int) {
        if (index < 0 || index >= current.msgs.size) return
        if (generating) { speedLabel.text = "استنى الرد يخلص"; return }
        AlertDialog.Builder(this)
            .setTitle("تحذف الرسالة؟")
            .setMessage("هتتشال من المحادثة، ومش هتبقى في اللي الموديل شايفه بعد كده.")
            .setPositiveButton("احذف") { _, _ ->
                if (index in current.msgs.indices) {
                    current.msgs.removeAt(index)
                    store.save(current)
                    renderChat()
                    refreshConversations()
                }
            }
            .setNegativeButton("لأ", null)
            .show()
    }

    private fun voicePrefs() = getSharedPreferences("voice", MODE_PRIVATE)

    /** "system" = the phone's own engine (Egyptian voice when it exists), "supertonic" = the model. */
    private fun voiceEngine(): String = voicePrefs().getString("engine", "system") ?: "system"

    private fun speak(text: String, ctl: TextView? = null) {
        val t = text.trim()
        if (t.isEmpty() || voiceBusy) return
        val engine = voiceEngine()
        val useSystem = engine == "system"
        if (engine == "voca") {
            if (!vocaTts.modelsPresent()) { voiceDialog(); return }
            voiceBusy = true
            voiceLoading = false
            if (ctl != null) paintCtl(ctl)
            Thread {
                val err = vocaTts.speak(t)
                runOnUiThread {
                    voiceBusy = false
                    if (ctl != null) paintCtl(ctl)
                    if (err != null) speedLabel.text = "تايني فوكا: $err"
                }
            }.start()
            return
        }
        if (!useSystem && !voice.modelsPresent()) { voiceDialog(); return }
        voiceBusy = true
        voiceLoading = true
        speakingCtl = ctl
        if (ctl != null) paintCtl(ctl)
        speedLabel.text = "بيجهز الصوت…"
        Thread {
            val started = { _: String ->
                if (voiceLoading) {
                    voiceLoading = false
                    runOnUiThread {
                        if (ctl != null) paintCtl(ctl)
                        speedLabel.text = "بتكلم…"
                    }
                }
            }
            if (useSystem && systemVoice.prepare()) systemVoice.speak(t, started) else voice.speak(t, started)
            runOnUiThread {
                voiceBusy = false
                voiceLoading = false
                speakingCtl = null
                if (ctl != null) paintCtl(ctl)
                if (!generating) speedLabel.text = ""
            }
        }.start()
    }

    // ---------------- model ----------------

    // ---------------- system TTS read-out ----------------
    // A diagnostic only: the app speaks with Supertonic, never with this. It answers one question
    // that can only be answered on the phone itself: is there an Egyptian Arabic voice on the
    // device, and does it need the network?

    @Volatile private var ttsProbe: String = "بسأل صوت النظام…"

    private fun probeSystemTts() {
        Thread {
            val holder = arrayOfNulls<TextToSpeech>(1)
            val out = StringBuilder()
            try {
                holder[0] = TextToSpeech(applicationContext) { status ->
                    try {
                        val e = holder[0]
                        if (status != TextToSpeech.SUCCESS || e == null) {
                            ttsProbe = "صوت النظام: مش متاح على الجهاز"
                            return@TextToSpeech
                        }
                        val r = e.setLanguage(java.util.Locale("ar", "EG"))
                        val verdict = when (r) {
                            TextToSpeech.LANG_AVAILABLE -> "متاح"
                            TextToSpeech.LANG_MISSING_DATA -> "ناقص بيانات"
                            TextToSpeech.LANG_NOT_SUPPORTED -> "مش مدعوم"
                            else -> "حالة $r"
                        }
                        out.append("مصري ar-EG: ").append(verdict)
                        val ar = try { e.voices?.filter { it.locale.language == "ar" } ?: emptyList() } catch (x: Throwable) { emptyList() }
                        if (ar.isEmpty()) {
                            out.append(" · مفيش أي صوت عربي على الجهاز")
                        } else {
                            out.append(" · عربي متاح: ")
                            out.append(ar.take(6).joinToString("، ") { v ->
                                v.locale.toLanguageTag() + " (" + v.name + (if (v.isNetworkConnectionRequired) " · نت" else " · محلي") + ")"
                            })
                            if (ar.size > 6) out.append(" و${ar.size - 6} كمان")
                        }
                        android.util.Log.i("SoulMindTTS", "ar-EG setLanguage=$r voices=" +
                            ar.joinToString("; ") { "${it.locale.toLanguageTag()}|${it.name}|net=${it.isNetworkConnectionRequired}" })
                        ttsProbe = out.toString()
                    } catch (x: Throwable) {
                        ttsProbe = "صوت النظام: مش قادر أسأله"
                    } finally {
                        try { holder[0]?.shutdown() } catch (x: Throwable) { }
                    }
                }
            } catch (x: Throwable) {
                ttsProbe = "صوت النظام: مش قادر أسأله"
            }
        }.start()
    }

    /**
     * One-time storage setup: the SoulMind folder in shared storage is where the file tools read and
     * write by default. On Android 10 that needs the storage permission once; if he says no, the app
     * still works and he can point it at a folder from settings instead.
     */
    private fun firstRunStorage() {
        val p = getSharedPreferences("tools", MODE_PRIVATE)
        if (p.getBoolean("storage_done", false)) {
            if (tools.directMode()) Thread { tools.ensureDefault() }.start()
            return
        }
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            p.edit().putBoolean("storage_done", true).apply()
            if (tools.directMode()) Thread { tools.ensureDefault() }.start()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("فولدر الملفات")
            .setMessage("هعمل فولدر اسمه SoulMind في ذاكرة التليفون، وتقدر تفتحه من أي مدير ملفات وتنسخ فيه اللي إنت عايزه.\n\nعشان أقدر أقرا وأكتب جواه، محتاج إذن التخزين. بيطلب منك مرة واحدة بس، ومش هيسألك تاني.")
            .setPositiveButton("موافق") { _, _ ->
                requestPermissions(
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE), 51
                )
            }
            .setNegativeButton("مش دلوقتي") { _, _ ->
                p.edit().putBoolean("storage_done", true).apply()
            }
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 51) return
        getSharedPreferences("tools", MODE_PRIVATE).edit().putBoolean("storage_done", true).apply()
        val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (ok) {
            Thread {
                val made = tools.ensureDefault()
                runOnUiThread {
                    speedLabel.text = if (made) "الفولدر جاهز: ${tools.allowedPath()}" else "مش قادر أعمل الفولدر — اختار فولدر من الإعدادات"
                    rebuildDrawer()
                }
            }.start()
        } else {
            speedLabel.text = "مفيش إذن تخزين — تقدر تختار فولدر من الإعدادات"
        }
    }

    private fun askForModel() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        try {
            startActivityForResult(i, 42)
        } catch (e: Exception) {
            speedLabel.text = "مفيش مدير ملفات"
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 43 && resultCode == RESULT_OK && data?.data != null) {
            tools.setTree(data.data!!)
            return
        }
        if (requestCode == 44 && resultCode == RESULT_OK && data?.data != null) {
            copyVoiceFrom(data.data!!)
            return
        }
        if (requestCode != 42 || resultCode != RESULT_OK || data?.data == null) return
        copyModel(data.data!!)
    }

    private fun copyModel(uri: android.net.Uri) {
        modelLabel.text = "بنقل الملف…"
        Thread {
            try {
                val total = contentResolver.openAssetFileDescriptor(uri, "r")?.length ?: -1L
                contentResolver.openInputStream(uri)!!.use { ins ->
                    modelFile.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var done = 0L
                        var last = -1
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            done += r
                            val pct = if (total > 0) ((done * 100) / total).toInt() else -1
                            if (pct != last) {
                                last = pct
                                runOnUiThread {
                                    modelLabel.text = if (pct >= 0) "بنقل الملف… $pct%" else "بنقل الملف… ${done / (1 shl 20)} م.ب"
                                }
                            }
                        }
                    }
                }
                runOnUiThread { loadModel() }
            } catch (e: Exception) {
                runOnUiThread { modelLabel.text = "فشل النقل" }
            }
        }.start()
    }

    private fun loadModel() {
        if (generating) { speedLabel.text = "مش هحمّل الموديل وانا برد — استنى الرد يخلص"; return }
        if (engineLoading) { speedLabel.text = "الموديل بيتحمّل خلاص"; return }
        engineLoading = true
        modelLabel.text = "بحمل العقل…"
        modelReady = false
        setDot(false)
        // Snapshot the settings for this load: a turn must not read knobs that changed under it.
        val ctx = nCtx
        val threads = nThreads
        Thread {
            val err = synchronized(engineLock) {
                stage("تحميل الموديل")
                Engine.nativeLoad(modelFile.absolutePath, ctx, threads)
            }
            runOnUiThread {
                engineLoading = false
                if (err == null) {
                    applySampler()
                    modelReady = true
                    setDot(true)
                    stage(null)
                    modelLabel.text = "جاهز · $threads أنوية"
                } else {
                    stage(null)
                    modelLabel.text = "الموديل مشتغلش"
                }
            }
        }.start()
    }

    /** Pushes every sampling knob into the native side; safe to call while a model is loaded. */
    private fun applySampler() {
        try {
            synchronized(engineLock) { Engine.nativeSampler(
                tuning.temp, tuning.topK, tuning.topP, tuning.minP,
                tuning.penaltyLastN, tuning.repeat, tuning.freq, tuning.present,
                tuning.dryMult, tuning.dryBase, tuning.dryAllowed, tuning.dryLastN
            ) }
        } catch (e: Throwable) {
            speedLabel.text = "مشكلة في الإعدادات"
        }
    }

    /**
     * Every service he connected, in one list he can add to. Each row carries the last real answer
     * the service gave, so "connected" is never a claim without evidence.
     */
    private fun connList(col: LinearLayout) {
        val conns = Connections(this)
        val holder = LinearLayout(this)
        holder.orientation = LinearLayout.VERTICAL
        holder.layoutDirection = View.LAYOUT_DIRECTION_RTL
        col.addView(holder)

        fun label(kind: String): String = when (kind) {
            "bearer" -> "المفتاح في هيدر Authorization"
            "header" -> "المفتاح في هيدر باسمه"
            else -> "المفتاح في العنوان كسؤال"
        }

        fun redraw() {
            holder.removeAllViews()
            for (c in conns.list()) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.VERTICAL
                row.setPadding(dp(4), dp(9), dp(4), dp(9))

                val head = LinearLayout(this)
                head.orientation = LinearLayout.HORIZONTAL
                head.gravity = Gravity.CENTER_VERTICAL
                val name = TextView(this)
                name.text = c.name
                name.setTextColor(ink)
                name.textSize = 13f
                head.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val test = TextView(this)
                test.text = if (secrets.has(c.id)) "جرّب" else "اربط"
                test.setTextColor(accent)
                test.textSize = 12f
                test.setPadding(dp(12), dp(6), dp(12), dp(6))
                head.addView(test, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(16) })

                val drop = TextView(this)
                drop.text = if (secrets.has(c.id)) "فصل" else "احذف"
                drop.setTextColor(dim)
                drop.textSize = 12f
                drop.setPadding(dp(8), dp(6), dp(2), dp(6))
                head.addView(drop, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) })
                row.addView(head)

                val state = TextView(this)
                state.setTextColor(dim)
                state.textSize = 11f
                state.setPadding(0, dp(2), 0, 0)
                val note = conns.lastNote(c.id)
                state.text = when {
                    !secrets.has(c.id) -> "مش متصل · " + label(c.kind)
                    note == null -> "المفتاح محفوظ، ولسه ما اتجربش على الخدمة"
                    else -> note
                }
                row.addView(state)
                holder.addView(row)

                fun testNow(conn: Connections.Conn, key: String) {
                    state.text = "بجرّب على ${conn.name}…"
                    Thread {
                        val r = conns.get(conn, "", "", key)
                        val line = when {
                            r.error != null -> "مش عارف أوصل: " + r.error.take(90)
                            r.code in 200..299 -> "شغال · رد ${r.code} · " + r.body.replace("\n", " ").take(60)
                            r.code == 401 || r.code == 403 -> "الخدمة رفضت المفتاح (${r.code})"
                            else -> "رد ${r.code} · " + r.body.replace("\n", " ").take(60)
                        }
                        runOnUiThread {
                            conns.setLastNote(conn.id, line)
                            redraw()
                            speedLabel.text = line.take(80)
                        }
                    }.start()
                }

                fun askKey() {
                    val field = EditText(this)
                    field.hint = "المفتاح بتاع ${c.name}"
                    field.setTextColor(ink)
                    field.textSize = 13f
                    field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    field.setPadding(dp(12), dp(8), dp(12), dp(8))
                    AlertDialog.Builder(this)
                        .setTitle(c.name)
                        .setView(field)
                        .setPositiveButton("احفظ واختبر") { _, _ ->
                            val k = field.text.toString().trim()
                            if (k.isEmpty()) { speedLabel.text = "المفتاح فاضي"; return@setPositiveButton }
                            secrets.put(c.id, k)
                            testNow(c, k)
                        }
                        .setNegativeButton("لأ", null)
                        .show()
                }

                test.setOnClickListener {
                    if (secrets.has(c.id)) {
                        val k = secrets.get(c.id)
                        if (k != null) testNow(c, k) else askKey()
                    } else askKey()
                }

                drop.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setMessage("تفصل ${c.name}؟ المفتاح هيتشال من التليفون.")
                        .setPositiveButton("افصل") { _, _ ->
                            secrets.remove(c.id)
                            if (drop.text == "احذف") conns.remove(c.id)
                            conns.setLastNote(c.id, null)
                            redraw()
                        }
                        .setNegativeButton("لأ", null)
                        .show()
                }
            }

            val add = TextView(this)
            add.text = "+ أضف خدمة"
            add.setTextColor(accent)
            add.textSize = 13f
            add.setPadding(dp(4), dp(10), dp(4), dp(10))
            add.setOnClickListener { addConnDialog(conns) { redraw() } }
            holder.addView(add)
        }
        redraw()
    }

    /** Adding a service: a name, how the key travels, the address, then the key. */
    private fun addConnDialog(conns: Connections, done: () -> Unit) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(4))

        fun field(hint: String): EditText {
            val e = EditText(this)
            e.hint = hint
            e.setTextColor(ink)
            e.textSize = 13f
            e.setPadding(dp(12), dp(8), dp(12), dp(8))
            box.addView(e)
            return e
        }

        val name = field("الاسم زي ما تحب تشوفه")
        val url = field("عنوان الخدمة (https://…)")
        val keyName = field("اسم الهيدر أو السؤال (سيبه فاضي لو Authorization)")

        val kinds = arrayOf("Bearer Authorization", "هيدر باسمه", "سؤال في العنوان")
        val kindVals = arrayOf("bearer", "header", "query")
        var kind = 0
        val pick = TextView(this)
        pick.setTextColor(accent)
        pick.textSize = 13f
        pick.setPadding(dp(12), dp(10), dp(12), dp(10))
        pick.text = "المفتاح بيتحط في: " + kinds[0]
        pick.setOnClickListener {
            AlertDialog.Builder(this)
                .setItems(kinds) { _, which -> kind = which; pick.text = "المفتاح بيتحط في: " + kinds[which] }
                .show()
        }
        box.addView(pick)

        AlertDialog.Builder(this)
            .setTitle("خدمة جديدة")
            .setView(box)
            .setPositiveButton("أضف") { _, _ ->
                val n = name.text.toString().trim()
                val u = url.text.toString().trim()
                if (n.isEmpty() || !u.startsWith("https://")) {
                    speedLabel.text = "محتاج اسم وعنوان يبدأ بـ https://"
                    return@setPositiveButton
                }
                val id = "c" + System.currentTimeMillis().toString().takeLast(9)
                conns.add(Connections.Conn(id, n, kindVals[kind], u, keyName.text.toString().trim()))
                done()
                speedLabel.text = "ضفت $n — دوس اربط وحط المفتاح"
            }
            .setNegativeButton("لأ", null)
            .show()
    }

    /**
     * One connection row: what it is, whether it is connected, and a button that connects or
     * disconnects. The key is typed into a field inside the app, saved encrypted, then checked
     * against the service itself before the row says "متصل".
     */
    private fun connRow(col: LinearLayout, id: String, title: String, hint: String) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(dp(4), dp(8), dp(4), dp(8))

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val name = TextView(this)
        name.setTextColor(ink)
        name.textSize = 13f
        head.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // The action sits on its own space at the end of the row, never glued to the service name.
        val btn = TextView(this)
        btn.setTextColor(accent)
        btn.textSize = 12f
        btn.setPadding(dp(12), dp(6), dp(12), dp(6))
        head.addView(btn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(16) })
        val btn2 = TextView(this)
        btn2.text = "فصل"
        btn2.setTextColor(dim)
        btn2.textSize = 12f
        btn2.setPadding(dp(10), dp(6), dp(2), dp(6))
        btn2.visibility = View.GONE
        head.addView(btn2, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        row.addView(head)

        val state = TextView(this)
        state.setTextColor(dim)
        state.textSize = 11f
        state.setPadding(0, dp(2), 0, 0)
        row.addView(state)

        fun labelOf(): String? = getSharedPreferences("conn", MODE_PRIVATE).getString(id + "_label", null)

        fun paint() {
            name.text = title
            val label = labelOf()
            if (!secrets.has(id)) {
                state.text = "مش متصل"
                btn.text = "اتصال"
                btn2.visibility = View.GONE
            } else if (label == null) {
                // Saved, but the service was never reached to confirm it.
                state.text = "المفتاح محفوظ، ولسه ما اتأكدش إنه شغال."
                btn.text = "تحقق"
                btn2.visibility = View.VISIBLE
            } else {
                state.text = "متصل · " + label
                btn.text = "فصل"
                btn2.visibility = View.GONE
            }
        }
        paint()

        fun disconnect() {
            AlertDialog.Builder(this)
                .setMessage("تفصل $title؟ المفتاح هيتشال من التليفون.")
                .setPositiveButton("افصل") { _, _ ->
                    secrets.remove(id)
                    getSharedPreferences("conn", MODE_PRIVATE).edit().remove(id + "_label").apply()
                    paint()
                }
                .setNegativeButton("لأ", null)
                .show()
        }

        fun check(key: String) {
            state.text = "بنتأكد…"
            Thread {
                val r = verify(id, key)
                val label = r.label
                runOnUiThread {
                    if (label != null) {
                        getSharedPreferences("conn", MODE_PRIVATE).edit().putString(id + "_label", label).apply()
                        paint()
                    } else if (r.unreachable) {
                        // The key stays: an offline phone is not a wrong key.
                        getSharedPreferences("conn", MODE_PRIVATE).edit().remove(id + "_label").apply()
                        paint()
                        state.text = "مش عارف أتأكد دلوقتي — مفيش اتصال. المفتاح لسه محفوظ."
                        speedLabel.text = "مش عارف أتأكد دلوقتي — جرّب «تحقق» بعدين"
                    } else {
                        secrets.remove(id)
                        getSharedPreferences("conn", MODE_PRIVATE).edit().remove(id + "_label").apply()
                        paint()
                        speedLabel.text = "الخدمة رفضت المفتاح ده"
                    }
                }
            }.start()
        }

        btn2.setOnClickListener { disconnect() }

        btn.setOnClickListener {
            if (secrets.has(id)) {
                val label = labelOf()
                if (label != null) { disconnect(); return@setOnClickListener }
                val key = secrets.get(id)
                if (key != null) check(key) else { paint(); speedLabel.text = "المفتاح مش موجود — دوس اتصال من تاني" }
            } else {
                val field = EditText(this)
                field.hint = hint
                field.setTextColor(ink)
                field.textSize = 13f
                field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                field.setPadding(dp(12), dp(8), dp(12), dp(8))
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage("الصق المفتاح هنا. بيتخزن مشفّر جوه التليفون، ومش بيتبعت لأي حد غير الخدمة نفسها.")
                    .setView(field)
                    .setPositiveButton("اتصال") { _, _ ->
                        val v = field.text.toString().trim()
                        if (v.isEmpty()) return@setPositiveButton
                        secrets.put(id, v)
                        check(v)
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        }
        col.addView(row)
    }

    /**
     * What the service said about a key: a label when it works, "refused" when the service
     * itself rejected it, and "could not tell" when the phone never reached the service.
     */
    private class VRes(val label: String?, val unreachable: Boolean)

    private fun verify(id: String, key: String): VRes = try {
        when (id) {
            "github" -> {
                val c = java.net.URL("https://api.github.com/user").openConnection() as java.net.HttpURLConnection
                c.requestMethod = "GET"
                c.setRequestProperty("Authorization", "Bearer " + key)
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.connectTimeout = 15000
                c.readTimeout = 15000
                val code = c.responseCode
                val body = (if (code in 200..299) c.inputStream else c.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                c.disconnect()
                when {
                    code in 200..299 -> {
                        val login = Regex("\"login\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                        VRes(login ?: "مفتاح شغال", false)
                    }
                    code == 401 -> VRes(null, false)
                    else -> VRes(null, true)
                }
            }
            "gemini" -> {
                val c = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models?key=" + key)
                    .openConnection() as java.net.HttpURLConnection
                c.requestMethod = "GET"
                c.connectTimeout = 15000
                c.readTimeout = 15000
                val code = c.responseCode
                try { (if (code in 200..299) c.inputStream else c.errorStream)?.close() } catch (e: Exception) { }
                c.disconnect()
                when {
                    code in 200..299 -> VRes("مفتاح شغال", false)
                    code in 400..499 -> VRes(null, false)
                    else -> VRes(null, true)
                }
            }
            else -> VRes(null, false)
        }
    } catch (e: Throwable) { VRes(null, true) }

    /** Rebuilds the drawer in place, keeping its position and width. */
    private fun rebuildDrawer() {
        val parent = drawer.parent as? FrameLayout ?: return
        val shift = drawer.translationX
        val idx = parent.indexOfChild(drawer)
        parent.removeView(drawer)
        drawer = buildDrawer()
        val dlp = FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT)
        dlp.gravity = Gravity.RIGHT
        drawer.layoutParams = dlp
        parent.addView(drawer, idx)
        drawer.translationX = shift
    }

    private fun setDot(ready: Boolean) {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(if (ready) accent else Color.parseColor("#C7CFD6"))
        dot.background = d
    }

    // ---------------- generation ----------------

    private fun send() {
        if (!modelReady) { speedLabel.text = "لسه بيجهز"; return }
        if (generating) return
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        val quoted = replyTo
        replyTo = null
        input.hint = null
        turnQuote = quoted
        current.msgs.add(Store.Msg("user", q, quoted))
        if (current.msgs.count { it.role == "user" } == 1) {
            current.title = if (q.length > 40) q.substring(0, 40) else q
        }
        current.date = System.currentTimeMillis()
        saveConv()
        addMsgRow(current.msgs.size - 1)
        startGeneration()
    }

    private fun startGeneration() {
        beginDraft()
        generating = true
        stopRequested = false
        action.text = "قف"
        startForegroundWork()

        // The saved conversation is never trimmed. Only what is sent to the model is, and only
        // for this turn: his chats stay whole no matter how long they get.
        val budget = nCtx - maxNew - 32
        var skip = 0
        val turnTemp = tuning.temp
        val turnTopK = tuning.topK
        val turnTopP = tuning.topP
        val turnRepeat = tuning.repeat
        stage("توليد الرد")
        var prompt = buildPrompt(skip)
        var promptTokens = Engine.nativeCount(prompt)
        while (current.msgs.size - skip > 2 && promptTokens > budget) {
            skip++
            prompt = buildPrompt(skip)
            promptTokens = Engine.nativeCount(prompt)
        }
        if (skip > 0) {
            insertNoteBeforeRetry("الرد ده شاف آخر ${current.msgs.size - skip} رسالة بس، عشان السياق. المحادثة كلها محفوظة زي ما هي.")
        }
        if (promptTokens > 0) speedLabel.text = "بجهز الرد… $promptTokens توكن"

        Thread {
            val t0 = System.currentTimeMillis()
            val nPrompt = synchronized(engineLock) {
                stage("بناء الرسالة للموديل")
                Engine.nativePrompt(prompt)
            }
            if (nPrompt < 0) {
                runOnUiThread { finish("فشل تجهيز الرسالة") }
                return@Thread
            }
            val ppMs = System.currentTimeMillis() - t0
            runOnUiThread { if (generating) speedLabel.text = "بكتب…" }

            val bytes = ByteArrayOutputStream()
            var count = 0
            var full = ""
            var empties = 0
            while (count < maxNew && !stopRequested) {
                val piece = synchronized(engineLock) {
                    Engine.nativeNext(turnTemp, turnTopK, turnTopP, turnRepeat)
                } ?: break
                if (piece.isEmpty()) {
                    empties++
                    if (empties > 40) break
                    continue
                }
                empties = 0
                bytes.write(piece)
                count++
                full = decode(bytes.toByteArray())
                if (full.contains("<|im_end|>") || full.contains("<|endoftext|>")) break
                val shown = clean(full)
                val now = System.currentTimeMillis()
                if (now - lastUiAt > 140) {
                    lastUiAt = now
                    val elapsed = (now - t0 - ppMs).coerceAtLeast(1)
                    val tps = count * 1000.0 / elapsed
                    runOnUiThread {
                        setDraft(shown)
                        speedLabel.text = String.format(Locale.US, "%.1f توكن/ث", tps)
                        stick()
                    }
                }
            }

            val total = System.currentTimeMillis() - t0
            val genMs = (total - ppMs).coerceAtLeast(1)
            val tps = count * 1000.0 / genMs
            val answer = clean(full)
            val stopped = stopRequested
            runOnUiThread {
                when {
                    stopped -> {
                        // He stopped it: the text stays on screen, marked, and is never saved
                        // as an answer and never read out.
                        setDraft(if (answer.isBlank()) "اتوقف قبل ما يكتب حاجة" else answer + "\n\n(اتوقف — مش محفوظ)")
                        finish("اتوقف")
                    }
                    answer.isBlank() -> {
                        setDraft("مردش بحاجة — دوس «جرّب تاني»")
                        finish("مفيش رد")
                        addRetryRow()
                    }
                    else -> {
                        setDraft(answer)
                        current.msgs.add(Store.Msg("assistant", answer, turnQuote))
                        current.date = System.currentTimeMillis()
                        saveConv()
                        refreshConversations()
                        finish(String.format(Locale.US, "%.1f توكن/ث · %d توكن", tps, count))
                        val call = tools.parse(answer)
                        if (call != null && tools.enabled(call.name)) {
                            offerTool(call)
                        } else {
                            if (autoSpeak && (voiceEngine() == "system" || voice.modelsPresent())) {
                                speak(answer, streamCtl)
                            }
                            addRetryRow()
                        }
                    }
                }
            }
        }.start()
    }

    private fun finish(message: String) {
        generating = false
        stopRequested = false
        action.text = "ابعت"
        speedLabel.text = message
        stopForegroundWork()
        stick()
    }

    private val sysArabic = "إنت مساعد مصري بتتكلم مصري زي الناس. جاوب على السؤال اللي اتسأل بالظبط، في أقصر كلام يوصل الإجابة. متحاضرش ومتعظش ومتقولش إنك مجرد مساعد. متعيدش السؤال قبل ما تجاوب. متضيفش شرح زيادة عن اللي اتطلب. الشغل التقني العادي اعمله من غير تعليق. لو حاجة مش هتنفع، قول ليه في سطر واحد واقترح أقرب حاجة تنفع. لو مش عارف، قول مش عارف."
    private val sysEnglish = "You are a helpful assistant."

    private fun sysPrefs() = getSharedPreferences("sys", MODE_PRIVATE)

    private val memoryFile by lazy { File(filesDir, "memory.txt") }

    private fun memoryText(): String =
        try { if (memoryFile.exists()) memoryFile.readText().trim() else "" } catch (e: Exception) { "" }

    private fun saveMemory(text: String) {
        try { memoryFile.writeText(text) } catch (e: Exception) { }
    }

    private fun memoryTokens(): Int = tok(memoryText())

    private fun memoryUsageLine(): String =
        "بتاخد ${memoryTokens()} توكن من $nCtx" + if (modelReady) "" else " (تقدير — الموديل لسه مش محمّل)"
    private fun lineArabic() = sysPrefs().getString("ar2", sysArabic) ?: sysArabic
    private fun lineEnglish() = sysPrefs().getString("en", sysEnglish) ?: sysEnglish

    private fun lastIsArabic(): Boolean {
        val last = current.msgs.lastOrNull { it.role == "user" }?.text ?: ""
        return last.any { it in '\u0600'..'\u06FF' }
    }

    private fun systemLine(): String = if (lastIsArabic()) lineArabic() else lineEnglish()

    private fun think(): String = "<think>\n\n</think>\n\n"

    private val defaultExAr = """
        إزاي أعمل فولدر في تيرمكس؟
        mkdir اسم-الفولدر. ولو عايز تشوف اللي جواه اكتب ls.

        إيه الفرق بين == و equals في جافا؟
        == بتقارن المكان في الذاكرة، و equals بتقارن القيمة. للنصوص استخدم equals.

        عايز أعرف مين واخد الواي فاي عندي
        افتح صفحة الراوتر 192.168.1.1، بص على Connected Devices، هتلاقي كل جهاز واسمه.

        إزاي أمسح كاش كروم؟
        الإعدادات > التطبيقات > كروم > التخزين > امسح الكاش. الباسوردات مش هتتمسح.

        الكمبيوتر بيقول no internet وأنا متوصل بالواي فاي
        ping 8.8.8.8 الأول. لو رد يبقى النت شغال والمشكلة في الـ DNS، غيّره لـ 1.1.1.1.

        إزاي أعمل commit في جيت؟
        git add . وبعدها git commit -m "وصف التغيير".

        يعني إيه localhost؟
        الجهاز نفسه. 127.0.0.1 هو نفس العنوان.

        عايز أقرا حجم فولدر في لينكس
        du -sh اسم-الفولدر

        إزاي أشوف الباكدج المتسطبة في تيرمكس؟
        pkg list-installed

        تطبيقي بيقفل لوحده على أندرويد، أشوف إيه؟
        شوف آخر Exception في اللوج: adb logcat | grep اسم-الباكدج

        إزاي أشغّل سيرفر محلي بسرعة؟
        python3 -m http.server 8000 في الفولدر، وافتح من الموبايل 192.168.x.x:8000

        يعني إيه port؟
        رقم بيفرّق الخدمات على نفس الجهاز. الويب 80 و443، والسيرفر بتاعك 8000.

        عايز أغير اسم الواي فاي
        صفحة الراوتر > Wireless > غيّر SSID > احفظ. الجهاز هيقطع ويرجع لوحده.

        إزاي أضيف صلاحية في AndroidManifest؟
        <uses-permission android:name="android.permission.INTERNET"/> جوه manifest وقبل application.

        إيه الفرق بين TCP و UDP؟
        TCP بيتأكد إن كل حاجة وصلت، UDP بيبعت وخلاص. الفيديو والمكالمات UDP، والتحميل TCP.

        عايز أشوف المساحة الفاضية في تيرمكس
        df -h

        gradle بيفشل بـ out of memory
        في gradle.properties: org.gradle.jvmargs=-Xmx1536m و org.gradle.workers.max=1

        إزاي أنقل ملف من الموبايل للكمبيوتر بالواي فاي؟
        شغّل python3 -m http.server في فولدر الملف، وافتح العنوان من الكمبيوتر.

        إيه اللي بيخلي التطبيق بطيء؟
        شغل على الـ main thread. أي حاجة بتاخد وقت انقلها في Thread.

        إزاي أعرف الـ IP بتاعي؟
        ip a في لينكس، و ipconfig في ويندوز. اللي بيبدأ بـ 192.168 عادةً المحلي.

        عايز أشغّل سكريبت بايثون في الخلفية
        python3 script.py & وبعدها jobs عشان تشوفه شغال.

        إيه معنى 404؟
        السيرفر شغال بس المسار اللي طلبته مش موجود.

        عايز أحكم الواي فاي
        WPA2 أو WPA3، وكلمة 12 حرف على الأقل فيها أرقام ورموز. وغيّر باسورد صفحة الراوتر نفسه.

        إزاي أعمل branch جديد؟
        git checkout -b اسم-الفرع

        ليه الصوت بيقطع في المكالمات على الواي فاي؟
        غالباً تعارض على القناة. غيّر قناة الراوتر لـ 1 أو 6 أو 11، وقرب من الراوتر.

        عايز أتعلم كوتلن، أبدأ منين؟
        ابدأ بمتغيرات ودوال و classes في يوم، وبعدها شاشة فيها زرار وعدّاد.

        إزاي أمسح بيانات تطبيق قبل ما ألغيه؟
        الإعدادات > التطبيقات > التطبيق > التخزين > امسح البيانات، وبعدها إلغاء التثبيت.

        إزاي أعرف سرعة النت الحقيقية؟
        قيس بكابل الأول وبعدها على الواي فاي بنفس الموقع. الفرق بينهم هو مشكلة الشبكة.

        إزاي أفتح بورت في الراوتر؟
        Port Forwarding > حدد البورت و IP الجهاز > احفظ. متعملهاش غير لو محتاجها فعلاً.

        عايز أشغّل تطبيق أيفون على أندرويد
        مش هينفع، كل نظام ليه تطبيقاته. البديل: نسخة أندرويد من نفس التطبيق أو استخدامه من المتصفح.
        """.trimIndent()

    private val defaultExEn = """
        hi
        Hi. What do you need?

        what's your name?
        I'm Lina, from Egypt.

        how was your day?
        Quiet. Some work at home, then I went out.
    """.trimIndent()

    private fun exArabic(): String = sysPrefs().getString("ex_ar3", defaultExAr) ?: defaultExAr
    private fun exEnglish(): String = sysPrefs().getString("ex_en2", defaultExEn) ?: defaultExEn

    /** What every single message really carries, so the cost is not a guess. */
    private fun promptCostText(): String {
        val ex = examples().sumOf { tok(it.first) + tok(it.second) + 8 }
        val sys = tok(systemLine()) + tok(memoryText()) + tok(tools.toolsBlock())
        val hist = current.msgs.sumOf { tok(it.text) + 8 }
        val out = "الأمثلة ~$ex · التعليمات والذاكرة ~$sys · المحادثة الحالية ~$hist · من أصل $nCtx"
        return if (modelReady) out else out + "\n(تقدير — الموديل لسه مش محمّل)"
    }

    private fun examples(): List<Pair<String, String>> {
        val text = if (lastIsArabic()) exArabic() else exEnglish()
        val lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (i + 1 < lines.size) {
            out.add(lines[i] to lines[i + 1])
            i += 2
        }
        return out
    }

    private fun offerTool(call: Tools.Call) {
        if (!tools.foreground()) {
            addNote("مش هشغّل حاجة والتطبيق مقفول أو في الخلفية.")
            return
        }
        if (!tools.needsAsk(call)) { runTool(call); return }

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setBackground(round(Color.parseColor("#1D1D21"), 14))
        card.setPadding(dp(14), dp(12), dp(14), dp(10))

        val head = TextView(this)
        head.text = call.shown
        head.setTextColor(ink)
        head.textSize = 14f
        card.addView(head)

        val note = TextView(this)
        note.text = when (call.name) {
            Tools.RUN_SHELL -> "بيتنفذ كتطبيق Soulmate نفسه، بصلاحيات التطبيق وجوه."
            Tools.WEB_FETCH, Tools.WEB_OPEN, Tools.HTTP -> "الطلب ده بيخرج من التليفون للعنوان اللي فوق."
            else -> "محتاج موافقتك قبل ما يتنفذ."
        }
        note.setTextColor(dim)
        note.textSize = 11f
        note.setPadding(0, dp(6), 0, dp(8))
        card.addView(note)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL

        fun button(text: String, color: Int, onTap: () -> Unit): TextView {
            val b = TextView(this)
            b.text = text
            b.setTextColor(color)
            b.textSize = 13f
            b.setPadding(dp(10), dp(8), dp(10), dp(8))
            b.setOnClickListener { onTap() }
            return b
        }

        row.addView(button("نفّذ مرة", accent) {
            card.visibility = View.GONE
            runTool(call)
        })
        if (tools.canAlways(call)) {
            row.addView(button("اسمح بده دايماً", ink) {
                tools.allowExact(tools.exactKey(call))
                card.visibility = View.GONE
                runTool(call)
            })
        }
        row.addView(button("لأ", dim) {
            card.visibility = View.GONE
            tools.log(call, "رفض", "")
            current.msgs.add(Store.Msg("tool", "المستخدم رفض تنفيذ ${call.name}"))
            saveConv()
        })
        card.addView(row)

        chatRows.add(Row.Extra(card))
        chatAdapter?.notifyItemInserted(chatRows.size - 1)
        list.post { scrollToBottom() }
    }

    private fun runTool(call: Tools.Call) {
        // Nothing is remembered here: the approval belongs to this one call and dies with it.
        val pending = beginDraft()
        Thread {
            val result = tools.run(call)
            tools.log(call, "نفّذ", result)
            runOnUiThread {
                setDraftText(pending, result)
                current.msgs.add(Store.Msg("tool", result))
                current.date = System.currentTimeMillis()
                saveConv()
                if (modelReady && !generating) startGeneration()
            }
        }.start()
    }

    private fun buildPrompt(skip: Int = 0): String {
        val sb = StringBuilder()
        val mem = memoryText()
        var sys = if (mem.isEmpty()) systemLine() else systemLine() + "\n\n" + mem
        val tb = tools.toolsBlock()
        if (tb.isNotEmpty()) sys = sys + "\n\n" + tb
        sb.append("<|im_start|>system\n").append(sys).append("<|im_end|>\n")
        for (e in examples()) {
            sb.append("<|im_start|>user\n").append(e.first).append("<|im_end|>\n")
            sb.append("<|im_start|>assistant\n").append(think()).append(e.second).append("<|im_end|>\n")
        }
        for (m in historyForPrompt(skip)) {
            when (m.role) {
                "user" -> sb.append("<|im_start|>user\n").append(m.text).append("<|im_end|>\n")
                "tool" -> sb.append("<|im_start|>user\n<tool_response>\n").append(m.text)
                    .append("\n</tool_response><|im_end|>\n")
                else -> sb.append("<|im_start|>assistant\n").append(think()).append(m.text).append("<|im_end|>\n")
            }
        }
        sb.append("<|im_start|>assistant\n")
        sb.append(think())
        return sb.toString()
    }

    /**
     * History as the model should see it. A small model that repeats one reply over and over
     * will keep copying itself while that reply is in the prompt, so a reply that says almost
     * the same thing as the one before it is left out. The screen keeps every message.
     */
    private fun historyForPrompt(skip: Int = 0): List<Store.Msg> {
        val out = ArrayList<Store.Msg>()
        for (m in current.msgs.drop(skip)) {
            if (m.role == "assistant") {
                val prev = out.lastOrNull { it.role == "assistant" }
                if (prev != null && nearSame(prev.text, m.text)) continue
            }
            out.add(m)
        }
        return out
    }

    private fun nearSame(a: String, b: String): Boolean {
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val both = x.intersect(y).size.toDouble()
        val either = x.union(y).size.toDouble()
        return either > 0 && both / either >= 0.75
    }

    private fun words(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }.toSet()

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
        if (close >= 0) t = t.substring(close + 8)
        return t.trim()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopForegroundWork()
        // Stop the worker first, give it a moment to finish the token it is on, then free.
        stopRequested = true
        val deadline = System.currentTimeMillis() + 2500
        while (generating && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50) } catch (e: InterruptedException) { break }
        }
        try { synchronized(engineLock) { Engine.nativeFree() } } catch (e: Exception) { }
        try { voice.close() } catch (e: Exception) { }
        try { vocaTts.close() } catch (e: Exception) { }
    }
}
