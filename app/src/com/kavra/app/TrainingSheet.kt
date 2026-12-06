package com.kavra.app

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Kaggle training panel: stores credentials, checks the notebook status and
 * opens the notebook in the browser. No fake progress: everything shown here
 * comes from the Kaggle API or is labelled as not configured.
 */
class TrainingSheet(
    private val ctx: Context,
    private val onModelReady: (File) -> Unit,
    private val onDismiss: () -> Unit
) {

    private val dialog = Dialog(ctx)
    private val ui = Handler(Looper.getMainLooper())

    private val bg = Color.parseColor("#151B23")
    private val surface = Color.parseColor("#1B2430")
    private val surface2 = Color.parseColor("#232E3C")
    private val accent = Color.parseColor("#4ADE80")
    private val textMain = Color.parseColor("#E8EEF6")
    private val textDim = Color.parseColor("#8A97A8")
    private val danger = Color.parseColor("#F87171")

    private lateinit var userEdit: EditText
    private lateinit var keyEdit: EditText
    private lateinit var slugEdit: EditText
    private lateinit var authStatus: TextView
    private lateinit var kernelStatus: TextView
    private lateinit var saveBtn: TextView
    private lateinit var liveText: TextView
    private lateinit var liveBar: ProgressBar
    private lateinit var downloadText: TextView
    private lateinit var downloadBar: ProgressBar
    private lateinit var downloadBtn: TextView
    private lateinit var quotaText: TextView
    private lateinit var resetText: TextView
    private lateinit var qualityText: TextView
    private var metrics: KaggleClient.Metrics? = null
    private val deviceBound = DeviceGuard.isBound(ctx)
    private val modelBound = ModelIntegrity.activeMatches(ctx, ModelStore(ctx))

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun label(text: String) = TextView(ctx).apply {
        this.text = text
        setTextColor(textMain)
        textSize = 13f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun field(hint: String, value: String, password: Boolean = false) =
        EditText(ctx).apply {
            this.hint = hint
            setText(value)
            setTextColor(textMain)
            setHintTextColor(textDim)
            textSize = 13f
            background = round(surface2, 12)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            if (password) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                inputType = InputType.TYPE_CLASS_TEXT
            }
        }

    private fun section(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = round(surface, 16)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun action(text: String, primary: Boolean = false) = TextView(ctx).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(if (primary) Color.parseColor("#08130C") else textMain)
        background = round(if (primary) accent else surface2, 12)
        setPadding(dp(10), dp(9), dp(10), dp(9))
    }

    private fun parseStatus(body: String): String {
        val m = Regex("\"status\"\\s*:\\s*\"([^\"]+)\"").find(body)
        val raw = m?.groupValues?.get(1) ?: body.trim()
        val upper = raw.uppercase()
        val human = when {
            "COMPLETE" in upper -> "Tamamlandı"
            "RUNNING" in upper -> "Çalışıyor"
            "QUEUED" in upper -> "Sırada"
            "ERROR" in upper || "FAILED" in upper -> "Hata"
            "CANCELED" in upper || "CANCELLED" in upper -> "İptal edildi"
            else -> raw.take(80)
        }
        val fail = Regex("\"failureMessage\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        return if (fail.isNullOrBlank()) human else "$human · $fail"
    }

    private fun currentClient(): KaggleClient? {
        val u = userEdit.text.toString().trim().replace(" ", "").lowercase()
            .ifEmpty { KaggleStore.username(ctx) }
        val k = keyEdit.text.toString().trim().ifEmpty { KaggleStore.apiKey(ctx) }
        if (u.isEmpty() || k.isEmpty()) return null
        return KaggleClient(u, k)
    }

    private fun refreshKernelStatus() {
        if (!deviceBound) {
            kernelStatus.text = L.t(
                "Bu cihaz bağlı değil (APP-DEVICE-001).",
                "This device is not bound (APP-DEVICE-001)."
            )
            kernelStatus.setTextColor(danger)
            return
        }
        val slug = slugEdit.text.toString().trim().replace(" ", "").lowercase()
        val client = currentClient()
        if (client == null) {
            kernelStatus.text = L.t("Önce kullanıcı adı ve API anahtarını kaydet.", "Save your username and API key first.")
            kernelStatus.setTextColor(textDim)
            return
        }
        kernelStatus.text = L.t("Durum alınıyor…", "Fetching status…")
        kernelStatus.setTextColor(textDim)
        Thread {
            val r = client.kernelStatus(slug)
            ui.post {
                if (r.ok) {
                    kernelStatus.text = L.t("Notebook: ", "Notebook: ") + parseStatus(r.body)
                    kernelStatus.setTextColor(textMain)
                    if (r.body.contains("\"status\":\"complete\"", true)) refreshMetrics()
                } else {
                    kernelStatus.text = L.t("Durum alınamadı (HTTP ${r.code}): ${r.body.take(160)}", "Could not fetch status (HTTP ${r.code}): ${r.body.take(160)}")
                    kernelStatus.setTextColor(danger)
                }
            }
        }.start()
    }

    private fun refreshProgress() {
        if (!deviceBound) {
            liveText.text = L.t(
                "Bu cihaz bağlı değil (APP-DEVICE-001).",
                "This device is not bound (APP-DEVICE-001)."
            )
            liveText.setTextColor(danger)
            return
        }
        val client = currentClient()
        if (client == null) {
            liveText.text = L.t("Önce kullanıcı adı ve API anahtarını kaydet.", "Save your username and API key first.")
            liveText.setTextColor(textDim)
            return
        }
        val slug = slugEdit.text.toString().trim().replace(" ", "").lowercase()
        liveText.text = L.t("Loglar okunuyor… (birkaç saniye)", "Reading logs… (a few seconds)")
        liveText.setTextColor(textDim)
        Thread {
            val (p, err) = client.liveProgress(slug)
            ui.post {
                if (p == null) {
                    liveText.text = err + "\n" + L.t("Son bilinen veri:", "Last known data:")
                    liveText.setTextColor(danger)
                    showCachedProgress()
                } else {
                    saveProgress(p)
                    updateQuota()
                    val remain = p.sessionRemainingSec.coerceAtLeast(0.0)
                    val h = (remain / 3600).toInt()
                    val m = ((remain % 3600) / 60).toInt()
                    val tok = String.format(Locale.US, "%.2fM", p.tokens)
                    val pct = (p.tokens / 100.0).coerceIn(0.0, 100.0)
                    val consistent = p.totalSteps > 0 && p.totalSteps >= p.step
                    val stepLine = if (consistent) {
                        L.t("Adım ${p.step} / ${p.totalSteps}", "Step ${p.step} / ${p.totalSteps}")
                    } else {
                        L.t(
                            "Adım ${p.step} · toplam adım geçersiz",
                            "Step ${p.step} · total step invalid"
                        )
                    }
                    liveText.text = stepLine + " · $tok token (%.1f%%)\n".format(Locale.US, pct) +
                        L.t("Loss ", "Loss ") + String.format(Locale.US, "%.3f", p.loss) + " · ${p.tps} tok/s\n" +
                        L.t("Oturum bitişine ~${h}s ${m}dk", "Session ends in ~${h}h ${m}m") +
                        if (!consistent) {
                            L.t(
                                "\nİlerleme token hedefine göre hesaplanır (eski train.py adım sayacı mikro-adım).",
                                "\nProgress is based on the token target (the old train.py counted micro-steps)."
                            )
                        } else ""
                    liveText.setTextColor(textMain)
                    liveBar.progress = (pct * 10).toInt()
                    updateQuality()
                }
            }
        }.start()
    }

    /** Kaggle resets the weekly GPU quota on Saturday 00:00 UTC. */
    private fun nextQuotaResetMs(): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        var days = (Calendar.SATURDAY - dow + 7) % 7
        if (days == 0) days = 7
        cal.add(Calendar.DAY_OF_MONTH, days)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun updateQuota() {
        val p = prefs()
        val tokens = p.getLong("prog_tokens", 0L)
        val tps = p.getInt("prog_tps", 0)
        val runHours = if (tps > 0 && tokens > 0) tokens.toDouble() / tps / 3600.0 else 0.0
        quotaText.text = if (runHours > 0) {
            String.format(
                Locale.US,
                L.t(
                    "Haftalık GPU kotası: 30 saat · bu koşu ~%.1f saat\nOturum sınırı: 10,5 saat",
                    "Weekly GPU quota: 30 h · this run ~%.1f h\nSession cap: 10.5 h"
                ),
                runHours
            )
        } else {
            L.t(
                "Haftalık GPU kotası: 30 saat\nBu koşu için henüz log verisi yok.",
                "Weekly GPU quota: 30 h\nNo log data for this run yet."
            )
        }
        val left = (nextQuotaResetMs() - System.currentTimeMillis()).coerceAtLeast(0L)
        val d = left / 86_400_000
        val h = (left % 86_400_000) / 3_600_000
        val m = (left % 3_600_000) / 60_000
        resetText.text = L.t(
            "Sıfırlanma: Cumartesi 00:00 UTC · ${d}g ${h}s ${m}dk sonra\n" +
                "Kaggle kotayı hesap genelinde tutar; uygulama yalnızca kendi son koşusunu ölçer.",
            "Resets: Saturday 00:00 UTC · in ${d}d ${h}h ${m}m\n" +
                "Kaggle tracks the quota per account; this app only measures its own last run."
        )
    }

    private fun prefs() = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)

    private fun saveProgress(p: KaggleClient.Progress) {
        val e = prefs().edit()
            .putInt("prog_step", p.step)
            .putInt("prog_total", p.totalSteps)
            .putLong("prog_tokens", (p.tokens * 1_000_000.0).toLong())
            .putLong("prog_loss_milli", (p.loss * 1000).toLong())
            .putInt("prog_tps", p.tps)
            .putLong("prog_time", System.currentTimeMillis())
        if (p.corpusTokens > 0) e.putLong("prog_corpus_tokens", p.corpusTokens)
        val ep = p.epoch
        if (ep != null) e.putLong("prog_epoch_milli", (ep * 1000).toLong())
        if (p.bestValLoss != null) {
            val prev = prefs().getLong("prog_val_best_milli", 0L)
            val now = (p.bestValLoss * 1000).toLong()
            e.putLong("prog_val_best_milli", if (prev in 1L until now) prev else now)
        }
        val v = p.valLoss
        if (v != null) {
            val lastStep = prefs().getInt("prog_val_step", -1)
            if (p.step != lastStep) {
                val hist = valHistory().toMutableList()
                hist.add(p.step to v)
                while (hist.size > 8) hist.removeAt(0)
                e.putString(
                    "prog_val_history",
                    hist.joinToString(";") { "${it.first}:${(it.second * 1000).toLong()}" }
                )
                e.putInt("prog_val_step", p.step)
                e.putLong("prog_val_loss_milli", (v * 1000).toLong())
                val prevBest = prefs().getLong("prog_val_best_milli", 0L)
                val nowBest = (v * 1000).toLong()
                e.putLong("prog_val_best_milli", if (prevBest in 1L until nowBest) prevBest else nowBest)
            }
        }
        e.apply()
    }

    private fun valHistory(): List<Pair<Int, Double>> =
        prefs().getString("prog_val_history", "").orEmpty()
            .split(';')
            .mapNotNull { part ->
                val p = part.split(':')
                val step = p.getOrNull(0)?.toIntOrNull()
                val milli = p.getOrNull(1)?.toLongOrNull()
                if (step != null && milli != null) step to milli / 1000.0 else null
            }

    /** Two consecutive rises in val loss is the first honest overfitting signal. */
    private fun overfittingWarning(): String? {
        val h = valHistory()
        if (h.size < 3) return null
        val last = h.takeLast(3).map { it.second }
        if (last[0] < last[1] && last[1] < last[2]) {
            return L.t(
                "Uyarı: val loss 2 ölçümdür artıyor. Overfitting riski; en iyi checkpoint korunmalı.",
                "Warning: val loss rose for 2 evals. Overfitting risk; keep the best checkpoint."
            )
        }
        return null
    }

    private fun updateQuality() {
        val p = prefs()
        val cachedLoss = p.getLong("prog_loss_milli", 0L) / 1000.0
        val cachedVal = p.getLong("prog_val_loss_milli", 0L) / 1000.0
        val cachedBest = p.getLong("prog_val_best_milli", 0L) / 1000.0
        val cachedEpoch = p.getLong("prog_epoch_milli", 0L) / 1000.0
        val corpusTokens = p.getLong("prog_corpus_tokens", 0L)
        val m = metrics

        val train = m?.loss?.takeIf { it > 0 } ?: cachedLoss.takeIf { it > 0 }
        val valLoss = m?.valLoss?.takeIf { it > 0 } ?: cachedVal.takeIf { it > 0 }
        val best = m?.bestVal?.takeIf { it > 0 } ?: cachedBest.takeIf { it > 0 }
        val epoch = m?.epoch?.takeIf { it > 0 } ?: cachedEpoch.takeIf { it > 0 }
            ?: if (m != null && m.tokens > 0 && corpusTokens > 0) {
                m.tokens.toDouble() / corpusTokens
            } else null

        fun f3(v: Double) = String.format(Locale.US, "%.3f", v)
        fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

        val lines = ArrayList<String>()
        lines.add(L.t("Train loss: ", "Train loss: ") + (train?.let { f3(it) } ?: "—"))
        lines.add(L.t("Val loss: ", "Val loss: ") + (valLoss?.let { f3(it) } ?: "—"))
        lines.add(L.t("Epoch: ", "Epoch: ") + (epoch?.let { f2(it) } ?: "—"))
        if (best != null) lines.add(L.t("En iyi val: ", "Best val: ") + f3(best))
        if (m != null) {
            val state = when (m.state) {
                "running" -> L.t("çalışıyor", "running")
                "done" -> L.t("tamamlandı", "done")
                "stopped" -> L.t("durdu", "stopped")
                "session_limit" -> L.t("oturum sınırı", "session limit")
                else -> m.state
            }
            lines.add(L.t("Durum: ", "State: ") + state + " · " + L.t("metrics.json", "metrics.json"))
        }

        val warn = overfittingWarning()
        val status = when {
            warn != null -> warn
            valLoss != null -> L.t(
                "Val loss izleniyor. 2 ölçüm üst üste artarsa uyarı çıkar.",
                "Val loss is tracked. A warning appears after 2 consecutive rises."
            )
            m != null -> L.t(
                "metrics.json'da val_loss yok. Değerlendirme kapalı olabilir.",
                "No val_loss in metrics.json. Evaluation may be disabled."
            )
            else -> L.t(
                "Val loss henüz yok. Bu koşu eski train.py kullanıyorsa val loss loglanmaz; yeni koşu 0.9.2 scriptiyle yazar.",
                "No val loss yet. If this run uses the old train.py, val loss is not logged; a new run writes it with the 0.9.2 script."
            )
        }
        qualityText.text = lines.joinToString("\n") + "\n\n" + status
        qualityText.setTextColor(
            when {
                warn != null -> danger
                valLoss != null -> accent
                else -> textDim
            }
        )
    }

    private fun refreshMetrics() {
        if (!deviceBound) {
            qualityText.text = L.t(
                "Bu cihaz bağlı değil (APP-DEVICE-001).",
                "This device is not bound (APP-DEVICE-001)."
            )
            qualityText.setTextColor(danger)
            return
        }
        val client = currentClient()
        if (client == null) {
            qualityText.text = L.t("Önce Kaggle bilgilerini kaydet.", "Save your Kaggle credentials first.")
            qualityText.setTextColor(danger)
            return
        }
        val slug = slugEdit.text.toString().trim().replace(" ", "").lowercase()
        qualityText.text = L.t("metrics.json aranıyor…", "Looking for metrics.json…")
        qualityText.setTextColor(textDim)
        Thread {
            val (m, err) = client.trainingMetrics(slug)
            ui.post {
                if (m == null) {
                    updateQuality()
                    qualityText.append("\n" + L.t("Metrik dosyası: $err", "Metrics file: $err"))
                    qualityText.setTextColor(textDim)
                } else {
                    if (m.valHistory.isNotEmpty()) {
                        val hist = m.valHistory.takeLast(8)
                        prefs().edit()
                            .putString(
                                "prog_val_history",
                                hist.joinToString(";") { "${it.first}:${(it.second * 1000).toLong()}" }
                            )
                            .putInt("prog_val_step", hist.last().first)
                            .putLong("prog_val_loss_milli", (hist.last().second * 1000).toLong())
                            .putLong(
                                "prog_val_best_milli",
                                (m.valHistory.minOf { it.second } * 1000).toLong()
                            )
                            .apply()
                    }
                    metrics = m
                    updateQuality()
                }
            }
        }.start()
    }

    private fun showCachedProgress() {
        val p = prefs()
        val whenMs = p.getLong("prog_time", 0L)
        if (whenMs == 0L) return
        val tokens = p.getLong("prog_tokens", 0L)
        val loss = p.getLong("prog_loss_milli", 0L) / 1000.0
        val step = p.getInt("prog_step", 0)
        val total = p.getInt("prog_total", 0)
        val tps = p.getInt("prog_tps", 0)
        val fmt = SimpleDateFormat("HH:mm", Locale.US).format(Date(whenMs))
        val remain = if (tps > 0) (10.5 * 3600.0) - (tokens.toDouble() / tps) else 0.0
        val h = (remain.coerceAtLeast(0.0) / 3600).toInt()
        val m = ((remain.coerceAtLeast(0.0) % 3600) / 60).toInt()
        val consistent = total > 0 && total >= step
        val stepLine = if (consistent) {
            L.t("Adım $step / $total", "Step $step / $total")
        } else {
            L.t("Adım $step · toplam adım geçersiz", "Step $step · total step invalid")
        }
        liveText.text = L.t(
            "Son veri $fmt · çevrimdışı olabilir\n",
            "Last data $fmt · may be offline\n"
        ) +
            stepLine + " · ${tokens / 1_000_000.0}M token\n" +
            L.t("Loss ", "Loss ") + String.format(Locale.US, "%.3f", loss) + " · $tps tok/s · ~${h}s ${m}m" +
            if (!consistent) {
                L.t(
                    "\nİlerleme token hedefine göre hesaplanır.",
                    "\nProgress is based on the token target."
                )
            } else ""
        liveText.setTextColor(textDim)
        liveBar.progress = ((tokens.toDouble() / 100_000_000.0).coerceIn(0.0, 1.0) * 1000).toInt()
        updateQuality()
    }

    private fun downloadModel() {
        if (!modelBound) {
            downloadText.text = L.t(
                "Model parmak izi değişti (MODEL-HASH-001); indirme kilitli.",
                "Model fingerprint changed (MODEL-HASH-001); download is locked."
            )
            downloadText.setTextColor(danger)
            return
        }
        if (!deviceBound) {
            downloadText.text = L.t(
                "Bu cihaz bağlı değil (APP-DEVICE-001).",
                "This device is not bound (APP-DEVICE-001)."
            )
            downloadText.setTextColor(danger)
            return
        }
        val client = currentClient()
        if (client == null) {
            downloadText.text = L.t("Önce Kaggle bilgilerini kaydet.", "Save your Kaggle credentials first.")
            downloadText.setTextColor(danger)
            return
        }
        val slug = slugEdit.text.toString().trim().replace(" ", "").lowercase()
        val store = ModelStore(ctx)
        downloadBtn.isEnabled = false
        downloadText.setTextColor(textDim)
        downloadText.text = L.t("Çıktı listesi alınıyor…", "Fetching output list…")
        downloadBar.progress = 0
        Thread {
            val (file, err) = client.downloadModel(slug, File(store.modelsDir, "model.gguf")) { done, total ->
                ui.post {
                    if (total > 0) {
                        downloadBar.progress = ((done.toDouble() / total) * 1000).toInt()
                        downloadText.text = String.format(
                            Locale.US, L.t("İndiriliyor… %.0f / %.0f MB", "Downloading… %.0f / %.0f MB"),
                            done / 1048576.0, total / 1048576.0
                        )
                    } else {
                        downloadText.text = String.format(
                            Locale.US, L.t("İndiriliyor… %.0f MB", "Downloading… %.0f MB"), done / 1048576.0
                        )
                    }
                    downloadText.setTextColor(textMain)
                }
            }
            ui.post {
                downloadBtn.isEnabled = true
                if (file == null) {
                    downloadText.text = L.t("İndirilemedi:\n$err", "Download failed:\n$err")
                    downloadText.setTextColor(danger)
                    return@post
                }
                val entry = store.describe(file)
                val problem = store.formatProblem(entry)
                if (file.length() < 50L * 1024 * 1024 || problem != null) {
                    file.delete()
                    val why = problem ?: L.t(
                        "Dosya çok küçük; model yerine test GGUF'u indirilmiş olabilir.",
                        "File is too small; a test GGUF may have been downloaded instead of a model."
                    )
                    downloadText.text = L.t(
                        "MODEL-ARCH-001 · İndirilen dosya kullanılamaz; silindi.\n$why",
                        "MODEL-ARCH-001 · Downloaded file is unusable; deleted.\n$why"
                    )
                    downloadText.setTextColor(danger)
                } else {
                    downloadText.text = L.t("Model hazır: ", "Model ready: ") + "${entry.name}\n${entry.metaLine}"
                    downloadText.setTextColor(accent)
                    onModelReady(file)
                }
            }
        }.start()
    }

    private fun saveAndTest() {
        if (!deviceBound) {
            authStatus.text = L.t(
                "Bu cihaz bağlı değil (APP-DEVICE-001).",
                "This device is not bound (APP-DEVICE-001)."
            )
            authStatus.setTextColor(danger)
            return
        }
        // Kaggle usernames never contain spaces; a display name like
        // "Yasin Takhirov" is a common paste mistake.
        val u = userEdit.text.toString().trim().replace(" ", "").lowercase()
            .ifEmpty { KaggleStore.username(ctx) }
        val k = keyEdit.text.toString().trim().ifEmpty { KaggleStore.apiKey(ctx) }
        val slug = slugEdit.text.toString().trim().replace(" ", "").lowercase()
        if (u.isNotEmpty() && userEdit.text.toString() != u) userEdit.setText(u)
        if (slug.isNotEmpty() && slugEdit.text.toString() != slug) slugEdit.setText(slug)
        if (u.isEmpty() || k.isEmpty()) {
            authStatus.text = L.t("Kullanıcı adı ve API anahtarı gerekli.", "Username and API key required.")
            authStatus.setTextColor(danger)
            return
        }
        KaggleStore.save(ctx, u, k, slug)
        authStatus.text = L.t("Bağlantı test ediliyor…", "Testing connection…")
        authStatus.setTextColor(textDim)
        saveBtn.isEnabled = false
        Thread {
            val r = KaggleClient(u, k).testCredentials()
            ui.post {
                saveBtn.isEnabled = true
                when {
                    r.ok -> {
                        authStatus.text = L.t("Bağlandı · $u", "Connected · $u")
                        authStatus.setTextColor(accent)
                        if (slug.isEmpty()) {
                            slugEdit.setText("$u/kavra-code-650m")
                        }
                        refreshKernelStatus()
                        refreshProgress()
                    }
                    r.code == 401 || r.code == 403 -> {
                        authStatus.text = L.t("Anahtar reddedildi (HTTP ${r.code}). kaggle.json içindeki key'i kullan.", "Key rejected (HTTP ${r.code}). Use the key from kaggle.json.")
                        authStatus.setTextColor(danger)
                    }
                    else -> {
                        authStatus.text = L.t("Bağlanamadı (HTTP ${r.code}): ${r.body.take(160)}", "Could not connect (HTTP ${r.code}): ${r.body.take(160)}")
                        authStatus.setTextColor(danger)
                    }
                }
            }
        }.start()
    }

    init {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(bg, 24)
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(ctx).apply {
            text = L.t("Eğitim · Kaggle", "Training · Kaggle")
            setTextColor(textMain)
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(ctx).apply {
            text = "✕"
            textSize = 18f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        card.addView(header)

        card.addView(TextView(ctx).apply {
            text = L.t(
                "Eğitim Kaggle GPU'sunda çalışır. Buradan kimlik bilgilerini " +
                    "kaydeder, notebook durumunu izlersin.",
                "Training runs on a Kaggle GPU. Save your credentials here and " +
                    "follow the notebook status."
            )
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(12))
        })

        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        if (!deviceBound) {
            val warn = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = round(Color.parseColor("#2A1717"), 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(10)
            warn.addView(TextView(ctx).apply {
                text = L.t("Bu cihaz bağlı değil", "This device is not bound")
                setTextColor(danger)
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            })
            warn.addView(TextView(ctx).apply {
                text = L.t(
                    "Uygulama verisi başka bir cihazdan taşınmış olabilir. " +
                        "Kaggle paneli kilitli. Kod: APP-DEVICE-001",
                    "App data may have been copied from another device. " +
                        "The Kaggle panel is locked. Code: APP-DEVICE-001"
                )
                setTextColor(textDim)
                textSize = 11f
                setPadding(0, dp(4), 0, 0)
            })
            body.addView(warn, lp)
        }

        if (!modelBound) {
            val warn = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = round(Color.parseColor("#2A2317"), 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(10)
            warn.addView(TextView(ctx).apply {
                text = L.t("Model parmak izi değişti", "Model fingerprint changed")
                setTextColor(danger)
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            })
            warn.addView(TextView(ctx).apply {
                text = L.t(
                    "Aktif modelin SHA-256 değeri kayıtlı değerle eşleşmiyor. " +
                        "GGUF indirme kilitli. Kod: MODEL-HASH-001",
                    "The active model's SHA-256 does not match the recorded value. " +
                        "GGUF download is locked. Code: MODEL-HASH-001"
                )
                setTextColor(textDim)
                textSize = 11f
                setPadding(0, dp(4), 0, 0)
            })
            body.addView(warn, lp)
        }

        // Credentials
        val authBox = section()
        authBox.addView(label("Kaggle bağlantısı"))
        authBox.addView(TextView(ctx).apply {
            text = L.t("kaggle.json → username ve key", "kaggle.json → username and key")
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        userEdit = field("Kullanıcı adı", KaggleStore.username(ctx))
        authBox.addView(userEdit)
        keyEdit = field("API anahtarı", "", password = true)
        val keyLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        keyLp.topMargin = dp(8)
        authBox.addView(keyEdit, keyLp)
        if (KaggleStore.apiKey(ctx).isNotEmpty()) {
            keyEdit.hint = L.t("Kayıtlı anahtar · değiştirmek için yaz", "Saved key · type to replace")
        }
        authStatus = TextView(ctx).apply {
            text = if (KaggleStore.username(ctx).isEmpty()) "Henüz yapılandırılmadı"
            else "Kayıtlı: ${KaggleStore.username(ctx)}"
            setTextColor(if (KaggleStore.username(ctx).isEmpty()) textDim else accent)
            textSize = 11f
            setPadding(0, dp(8), 0, dp(8))
        }
        authBox.addView(authStatus)
        saveBtn = action("Kaydet ve test et", primary = true)
        saveBtn.setOnClickListener { saveAndTest() }
        authBox.addView(saveBtn)
        body.addView(authBox)

        // Notebook status
        val kernelBox = section()
        val kernelLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        kernelLp.topMargin = dp(10)
        kernelBox.addView(label("Notebook"))
        kernelBox.addView(TextView(ctx).apply {
            text = L.t("owner/kernel-slug", "owner/kernel-slug")
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        slugEdit = field("kullanici/kavra-code-650m", KaggleStore.kernelSlug(ctx))
        kernelBox.addView(slugEdit)
        kernelStatus = TextView(ctx).apply {
            text = L.t("Durum sorgulanmadı", "Status not checked")
            setTextColor(textDim)
            textSize = 12f
            setPadding(0, dp(8), 0, dp(8))
        }
        kernelBox.addView(kernelStatus)

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val refresh = action("Durumu yenile")
        refresh.setOnClickListener { refreshKernelStatus() }
        actions.addView(refresh, LinearLayout.LayoutParams(0, dp(40), 1f))
        val open = action("Kaggle'da aç")
        val openLp = LinearLayout.LayoutParams(0, dp(40), 1f)
        openLp.marginStart = dp(8)
        open.setOnClickListener {
            val slug = slugEdit.text.toString().trim()
            if (slug.isEmpty()) {
                kernelStatus.text = L.t("Önce notebook slug gir.", "Enter the notebook slug first.")
                kernelStatus.setTextColor(danger)
                return@setOnClickListener
            }
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.kaggle.com/code/$slug")))
            } catch (t: Throwable) {
                kernelStatus.text = L.t("Tarayıcı açılamadı: ${t.message}", "Could not open browser: ${t.message}")
                kernelStatus.setTextColor(danger)
            }
        }
        actions.addView(open, openLp)
        kernelBox.addView(actions)
        body.addView(kernelBox, kernelLp)

        // Live progress parsed from the notebook log stream.
        val liveBox = section()
        val liveLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        liveLp.topMargin = dp(10)
        liveBox.addView(label(L.t("Canlı ilerleme", "Live progress")))
        liveBox.addView(TextView(ctx).apply {
            text = L.t("Notebook loglarından adım, loss, hız ve kalan süre", "Step, loss, speed and time left from notebook logs")
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        liveText = TextView(ctx).apply {
            text = L.t("Henüz sorgulanmadı", "Not checked yet")
            setTextColor(textDim)
            textSize = 13f
            setPadding(0, dp(4), 0, dp(6))
        }
        liveBox.addView(liveText)
        liveBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }
        liveBox.addView(liveBar)
        val liveBtn = action(L.t("İlerlemeyi getir", "Fetch progress"), primary = true)
        liveBtn.setOnClickListener { refreshProgress() }
        val liveBtnLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        )
        liveBtnLp.topMargin = dp(8)
        liveBox.addView(liveBtn, liveBtnLp)
        body.addView(liveBox, liveLp)

        // Training quality: train/val loss, epoch, overfitting warning.
        val qualityBox = section()
        val qualityLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        qualityLp.topMargin = dp(10)
        qualityBox.addView(label(L.t("Eğitim kalitesi", "Training quality")))
        qualityBox.addView(TextView(ctx).apply {
            text = L.t(
                "Train/val loss, epoch ve overfitting uyarısı",
                "Train/val loss, epoch and overfitting warning"
            )
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        qualityText = TextView(ctx).apply {
            text = L.t("Henüz veri yok", "No data yet")
            setTextColor(textDim)
            textSize = 12f
            setPadding(0, dp(2), 0, dp(6))
        }
        qualityBox.addView(qualityText)
        val metricsBtn = action(L.t("Metrikleri getir", "Fetch metrics"))
        metricsBtn.setOnClickListener { refreshMetrics() }
        val metricsLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        )
        metricsLp.topMargin = dp(4)
        qualityBox.addView(metricsBtn, metricsLp)
        body.addView(qualityBox, qualityLp)

        // Usage limit / reset information
        val quotaBox = section()
        val quotaLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        quotaLp.topMargin = dp(10)
        quotaBox.addView(label(L.t("Kullanım sınırı · Kaggle", "Usage limit · Kaggle")))
        quotaBox.addView(TextView(ctx).apply {
            text = L.t(
                "Haftalık GPU kotası ve sıfırlanma zamanı",
                "Weekly GPU quota and reset time"
            )
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        quotaText = TextView(ctx).apply {
            setTextColor(textMain)
            textSize = 12f
        }
        quotaBox.addView(quotaText)
        resetText = TextView(ctx).apply {
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(6), 0, 0)
        }
        quotaBox.addView(resetText)
        body.addView(quotaBox, quotaLp)

        // Model download
        val dlBox = section()
        val dlLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dlLp.topMargin = dp(10)
        dlBox.addView(label(L.t("Modeli indir", "Download model")))
        dlBox.addView(TextView(ctx).apply {
            text = L.t("Notebook çıktısındaki GGUF, kaldığı yerden devam ederek indirilir", "The GGUF in the notebook output downloads with resume support")
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(8))
        })
        downloadText = TextView(ctx).apply {
            text = L.t("Hazır olduğunda Q4_K_M dosyasını indir", "Download the Q4_K_M file when ready")
            setTextColor(textDim)
            textSize = 12f
            setPadding(0, dp(2), 0, dp(6))
        }
        dlBox.addView(downloadText)
        downloadBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }
        dlBox.addView(downloadBar)
        downloadBtn = action(L.t("GGUF'u indir", "Download GGUF"), primary = true)
        downloadBtn.setOnClickListener { downloadModel() }
        val dlBtnLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        )
        dlBtnLp.topMargin = dp(8)
        dlBox.addView(downloadBtn, dlBtnLp)
        body.addView(dlBox, dlLp)

        // Honest scope note
        body.addView(TextView(ctx).apply {
            text = L.t(
                "Not: Değerler Kaggle log akışından okunur; internet koparsa son " +
                    "bilinen veri zaman damgasıyla gösterilir. Eğitim sunucuda devam eder.",
                "Note: values come from the Kaggle log stream; if the connection " +
                    "drops, the last known values are shown with a timestamp. " +
                    "Training continues on the server."
            )
            setTextColor(textDim)
            textSize = 10f
            setPadding(dp(2), dp(10), dp(2), dp(2))
        })

        val scroll = ScrollView(ctx).apply { addView(body) }
        card.addView(scroll)

        val wrap = FrameLayout(ctx).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        wrap.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        dialog.setContentView(wrap)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { onDismiss() }
        updateQuota()
        updateQuality()
    }

    fun show() {
        dialog.show()
        if (KaggleStore.username(ctx).isNotEmpty() && KaggleStore.apiKey(ctx).isNotEmpty()) {
            refreshKernelStatus()
            refreshProgress()
        } else {
            showCachedProgress()
        }
        updateQuota()
        updateQuality()
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    fun dismiss() = dialog.dismiss()
}
