package com.kavra.app

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val bg = Color.parseColor("#0B0F14")
    private val surface = Color.parseColor("#151B23")
    private val surface2 = Color.parseColor("#1E2733")
    private val accent = Color.parseColor("#4ADE80")
    private val textMain = Color.parseColor("#E8EEF6")
    private val textDim = Color.parseColor("#8A97A8")
    private val errorColor = Color.parseColor("#F87171")

    private lateinit var messages: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var modelChip: TextView
    private lateinit var statusLine: TextView
    private lateinit var sendBtn: TextView

    private lateinit var store: ModelStore
    private val engine = KavraEngine()
    private val conversation = ArrayList<Pair<String, String>>()

    private var modelFile: File? = null
    private var modelName: String = ""
    private var models: List<ModelEntry> = emptyList()
    private var scanning = false
    private var loading = false
    private var sending = false
    private var smokeTesting = false
    private var greeted = false
    private var permissionLost = false
    private var sheet: ModelSheet? = null
    private var pendingListAfterScan = false
    private var awaitingAllFiles = false
    private var settingsSheet: SettingsSheet? = null
    private var trainingSheet: TrainingSheet? = null
    private var troubleshootSheet: TroubleshootSheet? = null

    private lateinit var chatStore: ChatStore
    private var sessions = ArrayList<Session>()
    private var currentSession: Session? = null
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerScrim: View
    private lateinit var drawerList: LinearLayout
    private lateinit var drawerSearch: EditText
    private var drawerOpen = false
    private var deviceBound = true

    private var temp = 0.7f
    private var topP = 0.9f
    private var maxTokens = 512
    private var maxCtx = 2048
    private var kvQ8 = false
    private var lowRamMode = "auto"
    private var systemPrompt = SettingsSheet.DEFAULT_SYSTEM_PROMPT

    private val pickModel = 1001
    private val pickFolder = 1002
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        CrashStore.install(this)
        L.load(this)
        store = ModelStore(this)
        chatStore = ChatStore(this)
        deviceBound = DeviceGuard.ensure(this)
        loadPrefs()
        setContentView(buildUi())
        loadHistory()
        restore()
    }

    override fun onDestroy() {
        super.onDestroy()
        Thread { engine.close() }.start()
    }

    /**
     * Android 15 (targetSdk 35) forces edge-to-edge, so the app must keep its own
     * content out of the status bar, navigation bar and keyboard.
     */
    private fun applySystemInsets(root: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.ime()
                )
                left = i.left; top = i.top; right = i.right; bottom = i.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            v.setPadding(left, top, right, bottom)
            insets
        }
        root.requestApplyInsets()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, radiusDp: Int): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radiusDp).toFloat()
        return d
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(10))
        }
        val handle = FrameLayout(this).apply {
            isClickable = true
            setOnClickListener { openDrawer() }
        }
        handle.addView(View(this).apply {
            setBackground(round(textDim, 3))
        }, FrameLayout.LayoutParams(dp(4), dp(28), Gravity.CENTER))
        bar.addView(handle, LinearLayout.LayoutParams(dp(30), dp(40)))

        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = "Kavra"
            setTextColor(textMain)
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        titles.addView(TextView(this).apply {
            text = L.t("cihazda · çevrimdışı", "on-device · offline")
            setTextColor(textDim)
            textSize = 11f
        })
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        bar.addView(TextView(this).apply {
            text = "＋"
            textSize = 22f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { newChat() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))

        bar.addView(TextView(this).apply {
            text = "🩺"
            textSize = 18f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { openTroubleshoot() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))

        bar.addView(TextView(this).apply {
            text = "🎓"
            textSize = 18f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { openTraining() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))

        bar.addView(TextView(this).apply {
            text = "⚙"
            textSize = 20f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { openSettings() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))

        root.addView(bar)

        statusLine = TextView(this).apply {
            text = L.t("Motor hazır", "Engine ready")
            setTextColor(textDim)
            textSize = 11f
            setPadding(dp(20), 0, dp(20), dp(8))
        }
        root.addView(statusLine)

        scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        messages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
            gravity = Gravity.BOTTOM
        }
        scroll.addView(messages, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll)

        val inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(14))
        }

        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 22)
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }

        input = EditText(this).apply {
            hint = "Mesaj yaz…"
            setHintTextColor(textDim)
            setTextColor(textMain)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            background = null
            setPadding(dp(14), dp(10), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        composer.addView(input)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, 0, 0)
        }

        modelChip = TextView(this).apply {
            text = L.t("Model yok", "No model")
            setTextColor(textMain)
            textSize = 12f
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = round(surface2, 14)
            setOnClickListener { onChipClick() }
        }
        controls.addView(modelChip)

        controls.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        sendBtn = TextView(this).apply {
            text = "↑"
            setTextColor(Color.parseColor("#08130C"))
            textSize = 20f
            gravity = Gravity.CENTER
            background = round(accent, 22)
            setOnClickListener { onSendOrStop() }
        }
        val sendLp = LinearLayout.LayoutParams(dp(44), dp(44))
        sendLp.marginStart = dp(8)
        controls.addView(sendBtn, sendLp)

        composer.addView(controls, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        inputBar.addView(composer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(inputBar)

        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        applySystemInsets(frame)
        buildDrawer(frame)
        return frame
    }

    private fun addBubble(text: String, fromUser: Boolean): TextView {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(if (fromUser) Color.parseColor("#08130C") else textMain)
            textSize = 15f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(if (fromUser) accent else surface, 18)
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = if (fromUser) Gravity.END else Gravity.START
        lp.topMargin = dp(6)
        lp.bottomMargin = dp(6)
        tv.maxWidth = (resources.displayMetrics.widthPixels * 0.84f).toInt()
        tv.setOnLongClickListener {
            val text = tv.text.toString()
            if (text.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Kavra", text))
                Toast.makeText(this, L.t("Kopyalandı", "Copied"), Toast.LENGTH_SHORT).show()
            }
            true
        }
        messages.addView(tv, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    /**
     * Replaces a plain answer bubble with text + monospace code blocks, each
     * with its own copy button. Used once generation finishes.
     */
    private fun renderRich(bubble: TextView, text: String) {
        if (!text.contains("```")) return
        val parent = bubble.parent as? LinearLayout ?: return
        val index = parent.indexOfChild(bubble)
        if (index < 0) return
        val lp = bubble.layoutParams as? LinearLayout.LayoutParams ?: return
        parent.removeViewAt(index)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = lp.gravity
        }
        val parts = text.split("```")
        parts.forEachIndexed { i, raw ->
            if (i % 2 == 0) {
                val body = raw.trim('\n')
                if (body.isEmpty()) return@forEachIndexed
                container.addView(TextView(this).apply {
                    this.text = body
                    setTextColor(textMain)
                    textSize = 15f
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    background = round(surface, 18)
                    maxWidth = (resources.displayMetrics.widthPixels * 0.84f).toInt()
                    setOnLongClickListener {
                        copyText(body)
                        true
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3); bottomMargin = dp(3) })
            } else {
                val nl = raw.indexOf('\n')
                val lang = if (nl > 0) raw.substring(0, nl).trim() else ""
                val code = (if (nl >= 0) raw.substring(nl + 1) else raw).trimEnd()
                if (code.isEmpty()) return@forEachIndexed
                val codeBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = round(surface2, 14)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                if (lang.isNotEmpty()) {
                    codeBox.addView(TextView(this).apply {
                        this.text = lang
                        setTextColor(textDim)
                        textSize = 10f
                    })
                }
                val codeView = TextView(this).apply {
                    this.text = code
                    setTextColor(Color.parseColor("#D7E4F5"))
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                    setTextIsSelectable(true)
                }
                codeBox.addView(HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(codeView)
                })
                val copy = TextView(this).apply {
                    this.text = L.t("Kopyala", "Copy")
                    setTextColor(accent)
                    textSize = 12f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setPadding(0, dp(6), 0, 0)
                    setOnClickListener { copyText(code) }
                }
                codeBox.addView(copy)
                container.addView(codeBox, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4); bottomMargin = dp(4) })
            }
        }
        parent.addView(container, index, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Kavra", text))
        Toast.makeText(this, L.t("Kopyalandı", "Copied"), Toast.LENGTH_SHORT).show()
    }

    private fun greetNoModel(permissionLost: Boolean) {
        if (greeted) return
        greeted = true
        when {
            permissionLost -> addBubble(
                L.t(
                    "Model klasörüne erişim kayboldu. Alttaki model " +
                        "düğmesinden “Klasör ekle” ile yeniden seç.",
                    "Lost access to the model folder. Use “Add folder” " +
                        "on the model button to pick it again."
                ),
                false
            )
            store.hasAllFilesAccess() -> addBubble(
                L.t(
                    "Merhaba. Ben Kavra.\n\nGGUF dosyası bulamadım. Dosyayı " +
                        "telefona attıktan sonra alttaki model düğmesinden " +
                        "“Yeniden tara” de; kendiliğinden bulurum.",
                    "Hello. I am Kavra.\n\nI could not find a GGUF file. Copy it " +
                        "to the phone, then tap “Rescan” on the model button; " +
                        "I will find it automatically."
                ),
                false
            )
            store.hasFolderPermission() -> addBubble(
                L.t(
                    "Seçilen klasörde GGUF yok. Alttaki model düğmesinden " +
                        "“Dosya aç” ile dosyayı seç ya da “Yeniden tara” de.",
                    "No GGUF in the selected folder. Use “Open file” or " +
                        "“Rescan” on the model button."
                ),
                false
            )
            else -> addBubble(
                L.t(
                    "Merhaba. Ben Kavra.\n\nHenüz model yok. Alttaki model " +
                        "düğmesine dokun: ya “Dosya aç” ile GGUF'unu seç ya da " +
                        "otomatik tarama için izin ver.",
                    "Hello. I am Kavra.\n\nThere is no model yet. Tap the model " +
                        "button: either pick your GGUF with “Open file” or allow " +
                        "automatic scanning."
                ),
                false
            )
        }
    }

    // ---------------- preferences & history ----------------

    private fun loadPrefs() {
        val p = getSharedPreferences("kavra", MODE_PRIVATE)
        temp = p.getFloat("temp", 0.7f)
        topP = p.getFloat("top_p", 0.9f)
        maxTokens = p.getInt("max_tokens", 512)
        maxCtx = p.getInt("max_ctx", 2048)
        kvQ8 = p.getBoolean("kv_q8", false)
        lowRamMode = p.getString("low_ram", "auto") ?: "auto"
        systemPrompt = p.getString("system_prompt", SettingsSheet.DEFAULT_SYSTEM_PROMPT)
            ?.takeIf { it.isNotBlank() } ?: SettingsSheet.DEFAULT_SYSTEM_PROMPT
    }

    private fun savePrefs() {
        getSharedPreferences("kavra", MODE_PRIVATE).edit()
            .putFloat("temp", temp)
            .putFloat("top_p", topP)
            .putInt("max_tokens", maxTokens)
            .putInt("max_ctx", maxCtx)
            .putBoolean("kv_q8", kvQ8)
            .putString("low_ram", lowRamMode)
            .putString("system_prompt", systemPrompt)
            .apply()
    }

    private fun loadHistory() {
        sessions = chatStore.load()
        val lastId = getSharedPreferences("kavra", MODE_PRIVATE)
            .getLong("last_session", 0L)
        val target = sessions.firstOrNull { it.id == lastId }
            ?: sessions.maxByOrNull { it.updated }
        if (target != null) openSession(target)
    }

    /** Copies one saved session into the visible conversation. */
    private fun openSession(s: Session) {
        currentSession = s
        conversation.clear()
        conversation.addAll(s.messages)
        messages.removeAllViews()
        for ((role, content) in conversation) {
            val bubble = addBubble(content, role == "user")
            if (role != "user" && content.contains("```")) renderRich(bubble, content)
        }
        greeted = conversation.isNotEmpty()
        getSharedPreferences("kavra", MODE_PRIVATE).edit()
            .putLong("last_session", s.id).apply()
        closeDrawer()
    }

    private fun ensureSession(firstUser: String) {
        if (currentSession != null) return
        val now = System.currentTimeMillis()
        val s = Session(now, chatStore.titleFor(firstUser), now)
        sessions.add(0, s)
        currentSession = s
        getSharedPreferences("kavra", MODE_PRIVATE).edit()
            .putLong("last_session", now).apply()
    }

    private fun saveHistory() {
        currentSession?.let { s ->
            s.messages.clear()
            s.messages.addAll(conversation)
            s.updated = System.currentTimeMillis()
            val firstUser = s.messages.firstOrNull { it.first == "user" }?.second ?: ""
            if (firstUser.isNotBlank()) s.title = chatStore.titleFor(firstUser)
        }
        saveSessions()
    }

    private fun saveSessions() {
        val snapshot = ArrayList(sessions)
        Thread { chatStore.save(snapshot) }.start()
    }

    private fun openSettings() {
        if (sending || loading) {
            Toast.makeText(this, L.t("Üretim sürerken ayar değiştirilemez", "Cannot change settings while generating"), Toast.LENGTH_SHORT).show()
            return
        }
        settingsSheet?.dismiss()
        val s = SettingsSheet(
            ctx = this,
            temp0 = temp,
            topP0 = topP,
            maxTokens0 = maxTokens,
            systemPrompt0 = systemPrompt,
            maxCtx0 = maxCtx,
            kvQ80 = kvQ8,
            lowRam0 = lowRamMode,
            modelLine = "Kavra ${versionName()} · " +
                (if (modelName.isEmpty()) L.t("model seçili değil", "no model selected") else modelName),
            onSave = { t, p, m, sp, mc, kq, lr ->
                temp = t
                topP = p
                maxTokens = m
                systemPrompt = sp
                maxCtx = mc
                kvQ8 = kq
                lowRamMode = lr
                savePrefs()
                statusLine.text = L.t("Ayarlar kaydedildi · yeniden yükleme gerekir", "Settings saved · reload required")
            },
            onClearChat = { clearChat() },
            onDismiss = { settingsSheet = null }
        )
        settingsSheet = s
        s.show()
    }

    /** Starts a fresh conversation without reloading the model. */
    private fun newChat() {
        if (sending) {
            Toast.makeText(this, L.t("Önce üretimi durdur", "Stop generation first"), Toast.LENGTH_SHORT).show()
            return
        }
        if (loading) {
            Toast.makeText(this, L.t("Model yükleniyor, bekle", "Model is loading, wait"), Toast.LENGTH_SHORT).show()
            return
        }
        conversation.clear()
        messages.removeAllViews()
        greeted = false
        currentSession = null
        input.text?.clear()
        getSharedPreferences("kavra", MODE_PRIVATE).edit()
            .putLong("last_session", 0L).apply()
        if (modelFile != null) {
            greeted = true
            addBubble(L.t("Yeni sohbet başladı. Ne üzerinde çalışalım?", "New chat started. What shall we work on?"), false)
        } else {
            greetNoModel(permissionLost)
        }
    }

    private fun openTroubleshoot() {
        troubleshootSheet?.dismiss()
        val s = TroubleshootSheet(
            ctx = this,
            store = store,
            versionName = versionName(),
            versionCode = versionCode(),
            loadedModelInfo = { if (engine.ready) engine.info() else "" },
            deepTest = { deepTest() },
            onDismiss = { troubleshootSheet = null }
        )
        troubleshootSheet = s
        s.show()
    }

    /**
     * Real deep test: loads the selected model (or reuses the loaded engine)
     * and generates 8 tokens. Returns measured numbers, never a placeholder.
     */
    private fun deepTest(): String {
        if (sending || loading) return L.t("Üretim/yükleme sürüyor; önce durdur.", "Generation/loading in progress; stop it first.")
        if (engine.ready) {
            return measureGeneration(engine, L.t("motor zaten yüklü", "engine already loaded"))
        }
        val pool = if (models.isEmpty()) {
            try {
                store.scan()
            } catch (_: Throwable) {
                emptyList()
            }
        } else {
            models
        }
        val wanted = store.slot(store.activeSlot())
        val entry = pool.firstOrNull {
            it.name == wanted && it.valid && it.localFile != null
        } ?: pool.firstOrNull { it.valid && it.localFile != null }
            ?: return L.t("Uygulama deposunda geçerli GGUF yok. Modeli önce içe aktar.", "No valid GGUF in app storage. Import a model first.")
        val file = entry.localFile ?: return L.t("Model dosyası bulunamadı.", "Model file not found.")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        val test = KavraEngine()
        val t0 = System.currentTimeMillis()
        val err = test.load(file.absolutePath, 256, threads, true, true)
        val loadMs = System.currentTimeMillis() - t0
        if (err != null) {
            test.close()
            return L.t("Motor yüklenemedi: $err", "Engine failed to load: $err")
        }
        return try {
            measureGeneration(test, L.t("yükleme $loadMs ms · ${entry.name}", "load $loadMs ms · ${entry.name}"))
        } finally {
            test.close()
        }
    }

    private fun measureGeneration(e: KavraEngine, loadNote: String): String {
        val t0 = System.currentTimeMillis()
        var firstByte = -1L
        var doneStats = ""
        var errText = ""
        val started = e.generate(
            arrayOf("user"), arrayOf("Merhaba"), 8, 0.7f, 0.9f,
            object : TokenSink {
                override fun onTokenBytes(bytes: ByteArray) {
                    if (firstByte < 0) firstByte = System.currentTimeMillis() - t0
                }

                override fun onFinished(stats: String) {
                    doneStats = stats
                }

                override fun onError(message: String) {
                    errText = message
                }
            }
        )
        if (!started) return L.t("Motor üretim başlatamadı.", "Engine could not start generation.")
        val totalMs = System.currentTimeMillis() - t0
        val mem = e.stats()
        val detail = when {
            errText.isNotBlank() -> "hata: $errText"
            doneStats.isNotBlank() -> doneStats
            else -> "8 token denendi · ${totalMs} ms"
        }
        return "$loadNote · ilk bayt ${firstByte.coerceAtLeast(0)} ms · $detail · $mem"
    }

    private fun openTraining() {
        trainingSheet?.dismiss()
        val s = TrainingSheet(
            ctx = this,
            onModelReady = { file ->
                val entry = store.describe(file)
                if (entry.valid) {
                    scanModels(autoLoad = false)
                    selectModel(entry)
                }
            },
            onDismiss = { trainingSheet = null }
        )
        trainingSheet = s
        s.show()
    }

    private fun clearChat() {
        if (sending) {
            Toast.makeText(this, L.t("Önce üretimi durdur", "Stop generation first"), Toast.LENGTH_SHORT).show()
            return
        }
        currentSession?.let { cur -> sessions.removeAll { it.id == cur.id } }
        currentSession = null
        conversation.clear()
        messages.removeAllViews()
        greeted = false
        getSharedPreferences("kavra", MODE_PRIVATE).edit()
            .putLong("last_session", 0L).apply()
        saveSessions()
        if (modelFile == null) {
            greetNoModel(permissionLost)
        } else {
            greeted = true
            addBubble(L.t("Sohbet temizlendi.", "Chat cleared."), false)
        }
    }

    /**
     * Keeps the system prompt and as many recent turns as fit in the context
     * window, leaving room for the answer. Prevents hard "bağlam dolu" errors.
     */
    private fun buildHistory(): ArrayList<Pair<String, String>> {
        val ctxSize = engine.contextSize()
        val history = ArrayList<Pair<String, String>>()
        if (ctxSize <= 0) {
            history.add("system" to systemPrompt)
            history.addAll(conversation)
            return history
        }
        val reserve = maxTokens + 64
        val budget = (ctxSize - reserve).coerceAtLeast(256)
        val kept = ArrayDeque<Pair<String, String>>()
        var used = engine.countTokens(systemPrompt).coerceAtLeast(0) + 8
        for (i in conversation.indices.reversed()) {
            val (role, content) = conversation[i]
            val cost = engine.countTokens(content).coerceAtLeast(0) + 8
            if (used + cost > budget) break
            kept.addFirst(role to content)
            used += cost
        }
        if (kept.isEmpty() && conversation.isNotEmpty()) {
            kept.addFirst(conversation.last())
        }
        history.add("system" to systemPrompt)
        history.addAll(kept)
        return history
    }

    // ---------------- model discovery ----------------

    private fun restore() {
        permissionLost = store.folderUri != null && !store.hasFolderPermission()
        val hasLocal = store.modelsDir.listFiles()?.any {
            it.isFile && it.name.lowercase().endsWith(".gguf")
        } == true
        if (store.hasAllFilesAccess() || store.hasFolderPermission() || hasLocal) {
            scanModels(autoLoad = true)
        } else {
            updateChip()
            greetNoModel(permissionLost)
        }
    }

    override fun onBackPressed() {
        if (drawerOpen) {
            closeDrawer()
            return
        }
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (awaitingAllFiles && store.hasAllFilesAccess()) {
            awaitingAllFiles = false
            statusLine.text = L.t("Erişim verildi · taranıyor…", "Access granted · scanning…")
            scanModels(autoLoad = true)
        }
    }

    private fun scanModels(autoLoad: Boolean) {
        if (scanning) return
        scanning = true
        if (autoLoad) statusLine.text = L.t("Modeller taranıyor…", "Scanning models…")
        Thread {
            var list: List<ModelEntry> = emptyList()
            var error: String? = null
            try {
                list = store.scan()
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            ui.post {
                scanning = false
                models = list
                if (modelName.isNotEmpty() && list.none { it.name == modelName }) {
                    Thread { engine.close() }.start()
                    modelFile = null
                    modelName = ""
                }
                updateChip()
                if (error != null) {
                    statusLine.text = L.t("Tarama hatası", "Scan failed")
                    addBubble(L.t("Klasör taranamadı: $error", "Could not scan folder: $error"), false)
                } else if (autoLoad) {
                    autoLoadModel()
                } else {
                    statusLine.text = if (list.isEmpty()) L.t("Model bulunamadı", "No model found")
                    else "${list.size} model bulundu"
                    if (pendingListAfterScan) {
                        pendingListAfterScan = false
                        openModelList()
                    }
                }
            }
        }.start()
    }

    private fun autoLoadModel() {
        if (models.isEmpty()) {
            statusLine.text = L.t("Model bulunamadı", "No model found")
            if (modelName.isEmpty()) greetNoModel(permissionLost)
            return
        }
        val slotFile = store.slot(store.activeSlot())
        val last = store.lastName
        val target = models.firstOrNull { it.name == slotFile && it.valid }
            ?: models.firstOrNull { it.name == last && it.valid }
            ?: models.singleOrNull { it.valid }
        if (target != null) {
            selectModel(target)
        } else {
            statusLine.text = L.t("${models.size} model bulundu", "${models.size} models found")
            if (!greeted) {
                greeted = true
                addBubble(
                    L.t(
                        "Birden fazla model bulundu. Alttaki “Modeller (${models.size})” " +
                            "düğmesinden birini seç.",
                        "Multiple models found. Pick one from the " +
                            "“Models (${models.size})” button below."
                    ),
                    false
                )
            }
        }
    }

    private fun onChipClick() {
        if (sending || loading) return
        openModelList()
    }

    private fun openModelList() {
        sheet?.dismiss()
        val s = ModelSheet(
            ctx = this,
            models = models,
            selectedName = modelName,
            activeSlot = store.activeSlot(),
            slotFast = store.slot("fast"),
            slotRepus = store.slot("repus"),
            hasAllFiles = store.hasAllFilesAccess(),
            hasFolder = store.hasFolderPermission(),
            onSelect = { entry ->
                store.setSlot(store.activeSlot(), entry.name)
                selectModel(entry)
            },
            onSelectSlot = { slot ->
                store.setActiveSlot(slot)
                val f = store.slot(slot)
                val m = models.firstOrNull { it.name == f && it.valid }
                if (m != null) selectModel(m) else {
                    statusLine.text = if (slot == "repus") L.t("Repus slotu boş", "Repus slot is empty") else L.t("Kavra Fast slotu boş", "Kavra Fast slot is empty")
                    updateChip()
                }
            },
            onAssign = { entry, slot ->
                store.setSlot(slot, entry.name)
                if (slot == store.activeSlot()) selectModel(entry) else updateChip()
            },
            onChanged = {
                pendingListAfterScan = true
                scanModels(autoLoad = false)
            },
            onOpenFile = { openFilePicker() },
            onGrantAll = { requestAllFiles() },
            onAddFolder = { openFolderPicker() },
            onDismiss = { sheet = null }
        )
        sheet = s
        s.show()
    }

    private fun requestAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (t: Throwable) {
                    Toast.makeText(this, L.t("Ayarlar açılamadı: ${t.message}", "Could not open settings: ${t.message}"), Toast.LENGTH_LONG).show()
                    return
                }
            }
            awaitingAllFiles = true
        } else {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 2003)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2003 && grantResults.isNotEmpty() &&
            grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            statusLine.text = L.t("Erişim verildi · taranıyor…", "Access granted · scanning…")
            scanModels(autoLoad = true)
        } else if (requestCode == 2003) {
            Toast.makeText(this, L.t("İzin verilmedi; yine de “Dosya aç” kullanabilirsin", "Permission denied; you can still use “Open file”"), Toast.LENGTH_LONG).show()
        }
    }

    private fun selectModel(entry: ModelEntry) {
        if (loading || sending) {
            Toast.makeText(this, L.t("Şu an meşgul", "Busy right now"), Toast.LENGTH_SHORT).show()
            return
        }
        val problem = store.slotProblem(entry)
        if (problem != null) {
            statusLine.text = L.t("Model uyumsuz", "Model is incompatible")
            addBubble(
                L.t(
                    "MODEL-ARCH-001 · $problem\n" +
                        "Kavra yalnızca kendi eğittiği llama GGUF'larını yükler.",
                    "MODEL-ARCH-001 · $problem\n" +
                        "Kavra only loads its own trained llama GGUFs."
                ),
                false
            )
            return
        }
        loading = true
        statusLine.text = L.t("Model hazırlanıyor…", "Preparing model…")
        val note = addBubble(L.t("Model yükleniyor: ${entry.name}", "Loading model: ${entry.name}"), false)
        val loadName = entry.name

        Thread {
            var file: File? = null
            var info: String? = null
            var error: String? = null
            var loadedCtx = 0
            var loadedLow = false
            var loadMs = 0L
            try {
                file = store.materialize(entry)
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val modelCtx = entry.contextLength.toIntOrNull() ?: 2048
                val nCtx = minOf(modelCtx, maxCtx).coerceAtLeast(512)
                val lowRam = shouldUseLowRam(entry, nCtx)
                loadedCtx = nCtx
                loadedLow = lowRam
                val t0 = System.currentTimeMillis()
                info = engine.load(file.absolutePath, nCtx, threads, kvQ8, lowRam)
                loadMs = System.currentTimeMillis() - t0
                if (info == null) error = engine.lastError ?: "bilinmiyor"
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            ui.post {
                loading = false
                if (file != null && info != null) {
                    modelFile = file
                    modelName = loadName
                    store.lastName = loadName
                    store.setSlot(store.activeSlot(), loadName)
                    updateChip()
                    val mode = if (loadedLow) L.t("katman akışı", "layer streaming") else L.t("hız", "speed")
                    statusLine.text = L.t(
                        "Hazır · ${entry.quant.ifEmpty { "model" }} · bağlam $loadedCtx · " +
                            "yükleme ${loadMs} ms · $mode · ${if (kvQ8) "KV Q8" else "KV F16"}",
                        "Ready · ${entry.quant.ifEmpty { "model" }} · context $loadedCtx · " +
                            "load ${loadMs} ms · $mode · ${if (kvQ8) "KV Q8" else "KV F16"}"
                    )
                    note.text = L.t("Model hazır: $loadName", "Model ready: $loadName")
                    val loaded = file
                    if (loaded != null) {
                        Thread {
                            val (before, hash) = ModelIntegrity.ensure(this@MainActivity, loaded)
                            if (before != null && before != hash) {
                                ui.post {
                                    addBubble(
                                        L.t(
                                            "Dikkat: model dosyasının SHA-256 parmak izi değişti. " +
                                                "Dosya değiştirilmiş olabilir; Kaggle indirmesi kilitlendi.",
                                            "Warning: the model file's SHA-256 fingerprint changed. " +
                                                "The file may have been replaced; Kaggle download is locked."
                                        ),
                                        false
                                    )
                                }
                            }
                        }.start()
                        runFirstInferenceTest(entry, loadMs)
                    }
                } else {
                    statusLine.text = L.t("Model yüklenemedi", "Model failed to load")
                    note.text = L.t("Model yüklenemedi.\nSebep: ${error ?: "bilinmiyor"}", "Model failed to load.\nReason: ${error ?: "unknown"}")
                }
            }
        }.start()
    }

    /**
     * First real-inference measurement for each model file: 8 tokens with the
     * loaded engine. Runs once per file (size + name key) and reports actual
     * load time, first byte, tok/s and RSS/PSS. Nothing is simulated.
     */
    private fun runFirstInferenceTest(entry: ModelEntry, loadMs: Long) {
        val key = "smoke_v1_${entry.name}_${entry.sizeBytes}"
        val prefs = getSharedPreferences("kavra", MODE_PRIVATE)
        if (prefs.getBoolean(key, false) || smokeTesting || !engine.ready) return
        smokeTesting = true
        sending = true
        sendBtn.text = "■"
        statusLine.text = L.t("İlk çıkarım testi…", "First inference test…")
        Thread {
            val result = measureGeneration(
                engine,
                L.t(
                    "yükleme $loadMs ms · ${entry.name}",
                    "load $loadMs ms · ${entry.name}"
                )
            )
            val failed = result.contains("hata:") || result.contains("başlatamadı") ||
                result.contains("could not start")
            if (!failed) prefs.edit().putBoolean(key, true).apply()
            ui.post {
                smokeTesting = false
                sending = false
                sendBtn.text = "↑"
                statusLine.text = if (failed) {
                    L.t("İlk çıkarım testi başarısız", "First inference test failed")
                } else {
                    L.t("Hazır · ilk çıkarım ölçüldü", "Ready · first inference measured")
                }
                addBubble(L.t("İlk çıkarım: ", "First inference: ") + result, false)
            }
        }.start()
    }

    private fun updateChip() {
        val n = models.size
        val slotName = if (store.activeSlot() == "repus") "Repus" else "Kavra Fast"
        modelChip.text = when {
            modelName.isNotEmpty() -> {
                val short = if (modelName.length > 18) modelName.take(17) + "…" else modelName
                "$slotName · $short"
            }
            n > 0 -> "$slotName · " + L.t("Modeller ($n)", "Models ($n)")
            else -> "$slotName · " + L.t("Model seç", "Select model")
        }
    }

    // ---------------- drawer & sessions ----------------

    private fun buildDrawer(frame: FrameLayout) {
        drawerScrim = View(this).apply {
            setBackgroundColor(Color.parseColor("#99000000"))
            visibility = View.GONE
            setOnClickListener { closeDrawer() }
        }
        frame.addView(drawerScrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val width = minOf((resources.displayMetrics.widthPixels * 0.82f).toInt(), dp(340))
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            setPadding(dp(16), dp(16), dp(16), dp(12))
            translationX = -width.toFloat()
            visibility = View.GONE
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = L.t("Sohbetler", "Chats")
            setTextColor(textMain)
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { closeDrawer() }
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        drawerPanel.addView(head)

        drawerPanel.addView(TextView(this).apply {
            text = L.t("＋  Yeni sohbet", "＋  New chat")
            setTextColor(Color.parseColor("#08130C"))
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = round(accent, 14)
            setPadding(0, dp(11), 0, dp(11))
            setOnClickListener {
                closeDrawer()
                newChat()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        drawerSearch = EditText(this).apply {
            hint = L.t("Sohbet ara", "Search chats")
            setHintTextColor(textDim)
            setTextColor(textMain)
            textSize = 13f
            isSingleLine = true
            background = round(surface2, 12)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    rebuildDrawerList()
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        drawerPanel.addView(drawerSearch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setPadding(0, dp(8), 0, 0)
        }
        drawerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(drawerList, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        drawerPanel.addView(scroll)

        drawerPanel.addView(TextView(this).apply {
            text = L.t("Uzun bas: yeniden adlandır / sil", "Long-press: rename / delete")
            setTextColor(textDim)
            textSize = 10f
            setPadding(0, dp(8), 0, 0)
        })
        frame.addView(drawerPanel, FrameLayout.LayoutParams(
            width, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun openDrawer() {
        if (drawerOpen) return
        rebuildDrawerList()
        drawerScrim.visibility = View.VISIBLE
        drawerPanel.visibility = View.VISIBLE
        drawerPanel.animate().translationX(0f).setDuration(180).start()
        drawerOpen = true
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerScrim.visibility = View.GONE
        val width = drawerPanel.width.takeIf { it > 0 }?.toFloat() ?: dp(320).toFloat()
        drawerPanel.animate().translationX(-width).setDuration(160)
            .withEndAction { drawerPanel.visibility = View.GONE }.start()
    }

    private fun rebuildDrawerList() {
        drawerList.removeAllViews()
        val query = if (::drawerSearch.isInitialized)
            drawerSearch.text.toString().trim().lowercase() else ""
        val filtered = sessions.filter { s ->
            query.isEmpty() || s.title.lowercase().contains(query) ||
                s.messages.any { it.second.lowercase().contains(query) }
        }.sortedByDescending { it.updated }
        if (filtered.isEmpty()) {
            drawerList.addView(TextView(this).apply {
                text = if (sessions.isEmpty())
                    L.t("Henüz sohbet yok. ＋ ile başla.", "No chats yet. Start with ＋.")
                else L.t("Eşleşen sohbet yok.", "No matching chat.")
                setTextColor(textDim)
                textSize = 12f
                setPadding(dp(4), dp(10), dp(4), dp(10))
            })
            return
        }
        val fmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        for (s in filtered) {
            val current = s.id == currentSession?.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                if (current) background = round(surface2, 12)
                isClickable = true
                setOnClickListener {
                    if (sending) {
                        Toast.makeText(
                            this@MainActivity,
                            L.t("Önce üretimi durdur", "Stop generation first"),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        openSession(s)
                    }
                }
                setOnLongClickListener {
                    sessionActions(s)
                    true
                }
            }
            row.addView(TextView(this).apply {
                text = if (s.title.isBlank()) L.t("Yeni sohbet", "New chat") else s.title
                setTextColor(if (current) accent else textMain)
                textSize = 13f
                typeface = Typeface.create(
                    Typeface.DEFAULT, if (current) Typeface.BOLD else Typeface.NORMAL
                )
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(TextView(this).apply {
                text = "${s.messages.size} " + L.t("mesaj", "messages") + " · " +
                    fmt.format(Date(s.updated))
                setTextColor(textDim)
                textSize = 10f
                setPadding(0, dp(2), 0, 0)
            })
            drawerList.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })
        }
    }

    private fun sessionActions(s: Session) {
        val items = arrayOf(
            L.t("Yeniden adlandır", "Rename"),
            L.t("Sil", "Delete")
        )
        AlertDialog.Builder(this)
            .setTitle(if (s.title.isBlank()) L.t("Sohbet", "Chat") else s.title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> renameSession(s)
                    1 -> confirmDeleteSession(s)
                }
            }
            .show()
    }

    private fun renameSession(s: Session) {
        val edit = EditText(this).apply {
            setText(s.title)
            setTextColor(textMain)
            setHintTextColor(textDim)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(L.t("Sohbeti yeniden adlandır", "Rename chat"))
            .setView(edit)
            .setPositiveButton(L.t("Kaydet", "Save")) { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isNotEmpty()) {
                    s.title = name
                    saveSessions()
                    rebuildDrawerList()
                }
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    private fun confirmDeleteSession(s: Session) {
        AlertDialog.Builder(this)
            .setTitle(L.t("Sohbeti sil", "Delete chat"))
            .setMessage(L.t(
                "Bu sohbet kalıcı olarak silinsin mi?",
                "Delete this chat permanently?"
            ))
            .setPositiveButton(L.t("Sil", "Delete")) { _, _ ->
                sessions.removeAll { it.id == s.id }
                if (currentSession?.id == s.id) {
                    currentSession = null
                    conversation.clear()
                    messages.removeAllViews()
                    greeted = false
                    getSharedPreferences("kavra", MODE_PRIVATE).edit()
                        .putLong("last_session", 0L).apply()
                    if (modelFile != null) {
                        greeted = true
                        addBubble(
                            L.t("Yeni sohbet başladı. Ne üzerinde çalışalım?",
                                "New chat started. What shall we work on?"),
                            false
                        )
                    } else {
                        greetNoModel(permissionLost)
                    }
                }
                saveSessions()
                rebuildDrawerList()
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    // ---------------- chat ----------------

    private fun onSendOrStop() {
        if (sending) {
            engine.stop()
            statusLine.text = L.t("Durduruluyor…", "Stopping…")
            return
        }
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        ensureSession(t)
        addBubble(t, true)
        conversation.add("user" to t)
        saveHistory()

        if (!engine.ready) {
            addBubble(
                if (modelFile == null) L.t("Model yüklü değil. Önce bir model seç.", "No model loaded. Pick a model first.")
                else L.t("Model yüklü değil ya da yüklenemedi.", "Model is not loaded or failed to load."),
                false
            )
            return
        }
        startGeneration()
    }

    private fun startGeneration() {
        sending = true
        sendBtn.text = "■"
        statusLine.text = L.t("Üretiliyor…", "Generating…")

        val bubble = addBubble("", false)
        val maxNew = maxTokens
        val genTemp = temp
        val genTopP = topP

        Thread {
            val history = buildHistory()
            val roles = history.map { it.first }.toTypedArray()
            val contents = history.map { it.second }.toTypedArray()

            val ok = engine.generate(roles, contents, maxNew, genTemp, genTopP, object : TokenSink {
                override fun onTokenBytes(bytes: ByteArray) {
                    val text = String(bytes, Charsets.UTF_8)
                    ui.post {
                        bubble.text = bubble.text.toString() + text
                        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }

                override fun onFinished(stats: String) {
                    ui.post {
                        val answer = bubble.text.toString()
                        if (answer.isNotEmpty()) {
                            conversation.add("assistant" to answer)
                            saveHistory()
                            renderRich(bubble, answer)
                        }
                        sending = false
                        sendBtn.text = "↑"
                        statusLine.text = stats + " · " + ramLine()
                    }
                }

                override fun onError(message: String) {
                    ui.post {
                        if (bubble.text.isEmpty()) bubble.text = L.t("Hata: $message", "Error: $message")
                        else bubble.text = bubble.text.toString() + "\n\n[" + L.t("Hata", "Error") + ": $message]"
                        sending = false
                        sendBtn.text = "↑"
                        statusLine.text = L.t("Hata", "Error") + " · " + ramLine()
                    }
                }
            })
            if (!ok) ui.post {
                sending = false
                sendBtn.text = "↑"
                statusLine.text = L.t("Motor hazır değil", "Engine is not ready")
            }
        }.start()
    }

    private fun versionCode(): Int = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    } catch (_: Throwable) {
        0
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun ramLine(): String {
        val native = engine.stats()
        if (native.isNotEmpty()) return native
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val max = rt.maxMemory() / (1024 * 1024)
        return "RAM ${used}/${max} MB"
    }

    /**
     * Auto mode: stream layers only when the weights + KV + compute headroom
     * do not fit in the currently available memory.
     */
    private fun shouldUseLowRam(entry: ModelEntry, nCtx: Int): Boolean {
        when (lowRamMode) {
            "on" -> return true
            "off" -> return false
        }
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val kvPerToken = if (kvQ8) 16L * 1024 else 30L * 1024
        val need = entry.sizeBytes + nCtx.toLong() * kvPerToken + 160L * 1024 * 1024
        return need > (mi.availMem * 0.85).toLong()
    }

    // ---------------- pickers ----------------

    private fun openFolderPicker() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            startActivityForResult(i, pickFolder)
        } catch (t: Throwable) {
            Toast.makeText(this, L.t("Klasör seçici açılamadı: ${t.message}", "Could not open folder picker: ${t.message}"), Toast.LENGTH_LONG).show()
        }
    }

    private fun openFilePicker() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, pickModel)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return

        when (requestCode) {
            pickFolder -> {
                store.rememberPermission(uri)
                statusLine.text = L.t("Klasör seçildi · taranıyor…", "Folder selected · scanning…")
                scanModels(autoLoad = true)
            }
            pickModel -> importFile(uri)
        }
    }

    private fun importFile(uri: Uri) {
        Toast.makeText(this, L.t("GGUF kopyalanıyor…", "Copying GGUF…"), Toast.LENGTH_SHORT).show()
        statusLine.text = L.t("Dosya kopyalanıyor…", "Copying file…")
        Thread {
            var file: File? = null
            var error: String? = null
            try {
                file = store.importFromUri(uri)
            } catch (t: Throwable) {
                error = t.message ?: t.javaClass.simpleName
            }
            ui.post {
                if (file == null) {
                    statusLine.text = L.t("Kopyalama hatası", "Copy failed")
                    Toast.makeText(this, L.t("Kopyalanamadı: $error", "Could not copy: $error"), Toast.LENGTH_LONG).show()
                } else {
                    statusLine.text = L.t("Model doğrulanıyor…", "Validating model…")
                    scanModels(autoLoad = false)
                    val entry = store.describe(file)
                    if (!entry.valid) {
                        file.delete()
                        statusLine.text = L.t("Geçersiz dosya", "Invalid file")
                        addBubble(L.t("Bu dosya geçerli bir GGUF değil; kopya silindi.", "This file is not a valid GGUF; the copy was deleted."), false)
                    } else {
                        selectModel(entry)
                    }
                }
            }
        }.start()
    }
}
