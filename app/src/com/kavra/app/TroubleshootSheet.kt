package com.kavra.app

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen troubleshoot panel: runs the checks, shows them grouped by
 * section and saves the report to /sdcard/Download/Kavra/ when it finishes.
 */
class TroubleshootSheet(
    private val ctx: Context,
    private val store: ModelStore,
    private val versionName: String,
    private val versionCode: Int,
    private val loadedModelInfo: () -> String,
    private val deepTest: (() -> String)?,
    private val onDismiss: () -> Unit
) {

    private val dialog = Dialog(ctx)
    private val ui = Handler(Looper.getMainLooper())

    private val bg = Color.parseColor("#0B0F14")
    private val surface = Color.parseColor("#151B23")
    private val surface2 = Color.parseColor("#1E2733")
    private val accent = Color.parseColor("#4ADE80")
    private val textMain = Color.parseColor("#E8EEF6")
    private val textDim = Color.parseColor("#8A97A8")
    private val danger = Color.parseColor("#F87171")
    private val warnColor = Color.parseColor("#FBBF24")

    private var running = false
    private var deepRunning = false
    private var report: TroubleshootReport? = null
    private var savedNote = ""

    private lateinit var summaryCard: LinearLayout
    private lateinit var summaryTitle: TextView
    private lateinit var summarySub: TextView
    private lateinit var summaryIcon: TextView
    private lateinit var progressText: TextView
    private lateinit var sectionsBox: LinearLayout
    private lateinit var runBtn: TextView
    private lateinit var shareBtn: TextView
    private lateinit var copyBtn: TextView
    private lateinit var deepResult: TextView
    private lateinit var deepBtn: TextView
    private lateinit var savedText: TextView

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    fun show() {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        applyInsets(root)

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(12), dp(8))
        }
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(ctx).apply {
            text = L.t("Sorun Giderme", "Troubleshoot")
            setTextColor(textMain)
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        titles.addView(TextView(ctx).apply {
            text = L.t("Cihazı, modeli, ağı ve eğitimi denetler", "Checks the device, model, network and training")
            setTextColor(textDim)
            textSize = 11f
        })
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(ctx).apply {
            text = L.t("Bitti", "Done")
            setTextColor(accent)
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(8), dp(8))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(20))
        }
        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll)

        summaryCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }
        val summaryRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summaryIcon = TextView(ctx).apply {
            text = "…"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(textMain)
            background = round(surface2, 24)
        }
        summaryRow.addView(summaryIcon, LinearLayout.LayoutParams(dp(48), dp(48)))
        val summaryTexts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        summaryTitle = TextView(ctx).apply {
            text = L.t("Kontrol ediliyor…", "Checking…")
            setTextColor(textMain)
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        summaryTexts.addView(summaryTitle)
        summarySub = TextView(ctx).apply {
            text = ""
            setTextColor(textDim)
            textSize = 12f
        }
        summaryTexts.addView(summarySub)
        summaryRow.addView(summaryTexts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        summaryCard.addView(summaryRow)

        progressText = TextView(ctx).apply {
            text = ""
            setTextColor(textDim)
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }
        summaryCard.addView(progressText)

        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        runBtn = actionButton(L.t("Yeniden çalıştır", "Run again"), primary = false)
        runBtn.setOnClickListener { if (!running) startRun() }
        buttons.addView(runBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
        shareBtn = actionButton(L.t("Paylaş", "Share"), primary = true)
        shareBtn.setOnClickListener { shareReport() }
        buttons.addView(shareBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            marginStart = dp(8)
        })
        summaryCard.addView(buttons)

        copyBtn = TextView(ctx).apply {
            text = L.t("Raporu kopyala", "Copy report")
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(8), 0, 0)
            setOnClickListener { copyReport() }
        }
        summaryCard.addView(copyBtn)
        content.addView(summaryCard)

        savedText = TextView(ctx).apply {
            text = L.t("Rapor, kontroller bitince otomatik kaydedilir.", "The report is saved automatically when checks finish.")
            setTextColor(textDim)
            textSize = 10f
            setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        content.addView(savedText)

        sectionsBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        content.addView(sectionsBox)

        content.addView(buildDeepCard())

        val wrap = FrameLayout(ctx).apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        wrap.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        dialog.setContentView(wrap)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        startRun()
    }

    private fun applyInsets(root: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                insets
            }
            root.requestApplyInsets()
        }
    }

    private fun actionButton(text: String, primary: Boolean): TextView = TextView(ctx).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(if (primary) Color.parseColor("#08130C") else textMain)
        background = round(if (primary) accent else surface2, 12)
    }

    private fun buildDeepCard(): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(12)
        card.layoutParams = lp
        card.addView(TextView(ctx).apply {
            text = L.t("Derin motor testi", "Deep engine test")
            setTextColor(textMain)
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        card.addView(TextView(ctx).apply {
            text = L.t("Modeli gerçekten yükler, 8 token üretir; yükleme süresini, " +
                "ilk baytı, tok/s ve RSS/PSS değerlerini ölçer.",
                "Really loads the model and generates 8 tokens; measures load time, " +
                    "first byte, tok/s and RSS/PSS. The chat model is not affected."
            )
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(3), 0, dp(8))
        })
        deepResult = TextView(ctx).apply {
            text = if (deepTest == null) L.t("Önce bir GGUF modeli seç.", "Pick a GGUF model first.") else ""
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(8), 0, 0)
        }
        deepBtn = actionButton(if (deepTest == null) "Model yok" else "Motoru test et", primary = false)
        deepBtn.isEnabled = deepTest != null
        deepBtn.setOnClickListener {
            if (deepTest != null && !deepRunning && !running) runDeepTest()
        }
        card.addView(deepBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ))
        card.addView(deepResult)
        return card
    }

    private fun startRun() {
        if (running) return
        running = true
        runBtn.isEnabled = false
        shareBtn.isEnabled = false
        copyBtn.isEnabled = false
        summaryTitle.text = L.t("Kontrol ediliyor…", "Checking…")
        summarySub.text = ""
        summaryIcon.text = "…"
        summaryIcon.setTextColor(textMain)
        summaryIcon.background = round(surface2, 24)
        progressText.text = L.t("Hazırlanıyor…", "Preparing…")
        savedText.text = L.t("Rapor, kontroller bitince otomatik kaydedilir.", "The report is saved automatically when checks finish.")
        sectionsBox.removeAllViews()

        val runner = TroubleshootRunner(
            ctx = ctx,
            store = store,
            versionName = versionName,
            versionCode = versionCode,
            loadedModelInfo = try {
                loadedModelInfo()
            } catch (_: Throwable) {
                ""
            }
        )
        Thread {
            runner.run(
                includeNetwork = true,
                onProgress = { done, total, label ->
                    ui.post {
                        progressText.text = "$done/$total · $label"
                    }
                },
                onDone = { result ->
                    // Keep the last deep-test measurement across reruns.
                    val carried = report?.deepTest
                    val merged = if (carried != null) result.copy(deepTest = carried) else result
                    val saved = TroubleshootFiles.save(ctx, merged)
                    ui.post {
                        running = false
                        report = merged
                        savedNote = saved.note
                        renderReport(merged, saved.note)
                    }
                }
            )
        }.start()
    }

    private fun renderReport(result: TroubleshootReport, saved: String) {
        runBtn.isEnabled = true
        shareBtn.isEnabled = true
        copyBtn.isEnabled = true
        deepBtn.isEnabled = deepTest != null && !deepRunning
        progressText.text = ""
        val color = when (result.result) {
            "error" -> danger
            "warn" -> warnColor
            else -> accent
        }
        summaryIcon.text = when (result.result) {
            "error" -> "!"
            "warn" -> "!"
            else -> "✓"
        }
        summaryIcon.setTextColor(color)
        summaryIcon.background = round(surface2, 24)
        summaryTitle.text = result.summary
        summaryTitle.setTextColor(color)
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(result.startedAt))
        summarySub.text = L.t("Kontrol edildi $stamp · ${String.format(Locale.US, "%.1f", result.durationMs / 1000.0)} sn", "Checked $stamp · ${String.format(Locale.US, "%.1f", result.durationMs / 1000.0)} s")
        savedText.text = saved

        sectionsBox.removeAllViews()
        val sections = result.checks.groupBy { it.section }
        for ((name, checks) in sections) {
            sectionsBox.addView(buildSection(name, checks))
        }
    }

    private fun buildSection(name: String, checks: List<CheckResult>): LinearLayout {
        val worst = when {
            checks.any { it.status == "error" } -> "error"
            checks.any { it.status == "warn" } -> "warn"
            checks.all { it.status == "skip" } -> "skip"
            else -> "ok"
        }
        val color = statusColor(worst)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(10)
        card.layoutParams = lp

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(ctx).apply {
            text = statusIcon(worst)
            setTextColor(color)
            textSize = 16f
        }, LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT))
        head.addView(TextView(ctx).apply {
            text = when (name) {
                "Cihaz & uygulama" -> L.t(name, "Device & app")
                "Model & motor" -> L.t(name, "Model & engine")
                "Ağ & Kaggle" -> L.t(name, "Network & Kaggle")
                "Eğitim" -> L.t(name, "Training")
                else -> name
            }
            setTextColor(textMain)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val arrow = TextView(ctx).apply {
            text = if (worst == "ok") "▸" else "▾"
            setTextColor(textDim)
            textSize = 14f
        }
        head.addView(arrow)
        card.addView(head)

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
            visibility = if (worst == "ok") View.GONE else View.VISIBLE
        }
        for (c in checks) body.addView(buildCheckRow(c))
        card.addView(body)

        head.setOnClickListener {
            val open = body.visibility == View.VISIBLE
            body.visibility = if (open) View.GONE else View.VISIBLE
            arrow.text = if (open) "▸" else "▾"
        }
        return card
    }

    private fun buildCheckRow(c: CheckResult): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(TextView(ctx).apply {
            text = statusIcon(c.status)
            setTextColor(statusColor(c.status))
            textSize = 14f
        }, LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT))

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(ctx).apply {
            text = c.title
            setTextColor(textMain)
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        col.addView(TextView(ctx).apply {
            text = c.code
            setTextColor(textDim)
            textSize = 10f
            typeface = Typeface.MONOSPACE
        })
        if (c.detail.isNotBlank()) {
            col.addView(TextView(ctx).apply {
                text = c.detail
                setTextColor(textDim)
                textSize = 12f
                setPadding(0, dp(2), 0, 0)
            })
        }
        if (c.hint.isNotBlank()) {
            col.addView(TextView(ctx).apply {
                text = "→ " + c.hint
                setTextColor(accent)
                textSize = 11f
                setPadding(0, dp(2), 0, 0)
            })
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun statusColor(status: String): Int = when (status) {
        "ok" -> accent
        "warn" -> warnColor
        "error" -> danger
        else -> textDim
    }

    private fun statusIcon(status: String): String = when (status) {
        "ok" -> "✓"
        "warn" -> "!"
        "error" -> "×"
        else -> "–"
    }

    private fun runDeepTest() {
        val fn = deepTest ?: return
        if (deepRunning || running) return
        deepRunning = true
        deepBtn.isEnabled = false
        deepResult.setTextColor(textDim)
        deepResult.text = L.t("Model yükleniyor ve 8 token üretiliyor…", "Loading model and generating 8 tokens…")
        Thread {
            val result = try {
                fn()
            } catch (t: Throwable) {
                "Derin test çöktü: " + t.javaClass.simpleName + ": " + (t.message ?: "")
            }
            val current = report
            if (current != null) {
                val updated = current.copy(deepTest = result)
                report = updated
                savedNote = TroubleshootFiles.save(ctx, updated).note
            }
            ui.post {
                deepRunning = false
                deepBtn.isEnabled = true
                deepResult.setTextColor(textMain)
                deepResult.text = result
                if (current != null) {
                    savedText.text = savedNote
                }
            }
        }.start()
    }

    fun dismiss() = dialog.dismiss()

    private fun shareReport() {
        val r = report ?: return
        val text = TroubleshootFiles.renderText(ctx, r)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, L.t("Kavra sorun giderme raporu", "Kavra troubleshoot report"))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            ctx.startActivity(Intent.createChooser(intent, L.t("Raporu paylaş", "Share report")))
        } catch (_: Throwable) {
            Toast.makeText(ctx, L.t("Paylaşım açılamadı", "Could not open share"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyReport() {
        val r = report ?: return
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Kavra raporu", TroubleshootFiles.renderText(ctx, r)))
        Toast.makeText(ctx, L.t("Rapor kopyalandı", "Report copied"), Toast.LENGTH_SHORT).show()
    }
}
