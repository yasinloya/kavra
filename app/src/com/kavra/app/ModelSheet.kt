package com.kavra.app

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * In-app model picker styled like a workspace sheet: header, two model slots
 * (Kavra Fast / Repus), auto-found list, refresh/close, and actions at the
 * bottom. The system folder picker is only opened from the explicit
 * "Klasör ekle" action.
 */
class ModelSheet(
    private val ctx: Context,
    private val models: List<ModelEntry>,
    private val selectedName: String,
    activeSlot: String,
    private val slotFast: String?,
    private val slotRepus: String?,
    private val hasAllFiles: Boolean,
    private val hasFolder: Boolean,
    private val onSelect: (ModelEntry) -> Unit,
    private val onSelectSlot: (String) -> Unit,
    private val onAssign: (ModelEntry, String) -> Unit,
    private val onChanged: () -> Unit,
    private val onOpenFile: () -> Unit,
    private val onGrantAll: () -> Unit,
    private val onAddFolder: () -> Unit,
    private val onDismiss: () -> Unit
) {

    private val dialog = Dialog(ctx)
    private val store = ModelStore(ctx)

    private val bg = Color.parseColor("#151B23")
    private val surface = Color.parseColor("#1B2430")
    private val surface2 = Color.parseColor("#232E3C")
    private val accent = Color.parseColor("#4ADE80")
    private val textMain = Color.parseColor("#E8EEF6")
    private val textDim = Color.parseColor("#8A97A8")
    private val errorColor = Color.parseColor("#F87171")

    private var slot = activeSlot
    private val slotCards = LinkedHashMap<String, LinearLayout>()
    private val slotBadges = LinkedHashMap<String, TextView>()

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun roundStroke(fill: Int, stroke: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(2), stroke)
        }

    private fun slotLabel(name: String): String =
        if (name == "repus") "Repus" else "Kavra Fast"

    private fun shortSlotLabel(name: String): String =
        if (name == "repus") "Repus" else "Fast"

    private fun paintSlots() {
        slotCards.forEach { (name, card) ->
            val active = slot == name
            card.background = if (active) roundStroke(surface2, accent, 16) else round(surface, 16)
            slotBadges[name]?.visibility = if (active) View.VISIBLE else View.GONE
        }
    }

    /**
     * One selectable slot card with the planned model class. Values are
     * estimates for the target quantisation, not measurements; a real assigned
     * file adds its own quant and size.
     */
    private fun slotCard(name: String): LinearLayout {
        val isFast = name == "fast"
        val assigned = if (isFast) slotFast else slotRepus
        val entry = models.firstOrNull { it.name == assigned }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(118)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            setOnClickListener {
                slot = name
                paintSlots()
                onSelectSlot(name)
            }
        }

        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(ctx).apply {
            text = slotLabel(name)
            setTextColor(textMain)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val badge = TextView(ctx).apply {
            text = L.t("AKTİF", "ACTIVE")
            setTextColor(Color.parseColor("#08130C"))
            textSize = 8f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = round(accent, 8)
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        slotBadges[name] = badge
        titleRow.addView(badge)
        card.addView(titleRow)

        card.addView(TextView(ctx).apply {
            text = if (isFast) L.t("Hızlı AI · 650M", "Fast AI · 650M")
            else L.t("Kod & Ajan · 1.5B", "Code & Agent · 1.5B")
            setTextColor(if (isFast) accent else Color.parseColor("#60A5FA"))
            textSize = 10f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(3), 0, 0)
        })

        val quant = entry?.quant?.takeIf { it.isNotEmpty() } ?: "Q4_K_M"
        card.addView(TextView(ctx).apply {
            text = quant + " · " +
                if (isFast) L.t("≈0,5 GB RAM · 2048 bağlam", "≈0.5 GB RAM · 2048 ctx")
                else L.t("≈1,1 GB RAM · 4096 bağlam", "≈1.1 GB RAM · 4096 ctx")
            setTextColor(textDim)
            textSize = 10f
            setPadding(0, dp(2), 0, 0)
        })
        card.addView(TextView(ctx).apply {
            text = if (isFast) L.t("~15–25 tok/s · RAM'de", "~15–25 tok/s · in RAM")
            else L.t("~8–12 tok/s · RAM'de", "~8–12 tok/s · in RAM")
            setTextColor(textDim)
            textSize = 10f
            setPadding(0, dp(1), 0, 0)
        })

        card.addView(TextView(ctx).apply {
            text = if (entry != null) {
                "✓ " + entry.name + " (" + (entry.sizeBytes / (1024 * 1024)) + " MB)"
            } else {
                L.t("Boş · model ata", "Empty · assign a model")
            }
            setTextColor(if (entry != null) accent else Color.parseColor("#5F6D7E"))
            textSize = 9f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(5), 0, 0)
        })
        slotCards[name] = card
        return card
    }

    private fun renameDialog(entry: ModelEntry) {
        val edit = EditText(ctx).apply {
            setText(entry.name.removeSuffix(".gguf"))
            setTextColor(textMain)
            setHintTextColor(textDim)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(ctx)
            .setTitle(L.t("Yeniden adlandır", "Rename"))
            .setView(edit)
            .setPositiveButton(L.t("Kaydet", "Save")) { _, _ ->
                val (_, err) = store.rename(entry, edit.text.toString())
                if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    private fun deleteDialog(entry: ModelEntry) {
        AlertDialog.Builder(ctx)
            .setTitle(L.t("Modeli sil", "Delete model"))
            .setMessage(L.t("${entry.name} silinsin mi?", "Delete ${entry.name}?"))
            .setPositiveButton(L.t("Sil", "Delete")) { _, _ ->
                val err = store.delete(entry)
                if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show()
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    private fun manageDialog(entry: ModelEntry) {
        val actions = arrayOf(
            L.t("Fast slotuna ata", "Assign to Fast slot"),
            L.t("Repus slotuna ata", "Assign to Repus slot"),
            L.t("Yeniden adlandır", "Rename"),
            L.t("Sil", "Delete")
        )
        AlertDialog.Builder(ctx)
            .setTitle(entry.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0, 1 -> {
                        val target = if (which == 0) "fast" else "repus"
                        onAssign(entry, target)
                        Toast.makeText(ctx, L.t("${slotLabel(target)} slotuna atandı", "Assigned to ${slotLabel(target)} slot"), Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                    2 -> renameDialog(entry)
                    3 -> deleteDialog(entry)
                }
            }
            .show()
    }

    init {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(bg, 24)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        // Header
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val icon = TextView(ctx).apply {
            text = "📁"
            textSize = 22f
            gravity = Gravity.CENTER
            background = round(surface2, 14)
        }
        header.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))

        val titles = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titles.addView(TextView(ctx).apply {
            text = L.t("Modeller", "Models")
            setTextColor(textMain)
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        titles.addView(TextView(ctx).apply {
            text = if (models.isEmpty()) L.t("Henüz model bulunamadı", "No models found yet")
            else L.t("${models.size} model · slot seç, modele dokun", "${models.size} models · pick a slot, tap a model")
            setTextColor(textDim)
            textSize = 12f
        })
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val refresh = TextView(ctx).apply {
            text = "↻"
            textSize = 20f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener { dialog.dismiss(); onChanged() }
        }
        header.addView(refresh, LinearLayout.LayoutParams(dp(40), dp(40)))

        val close = TextView(ctx).apply {
            text = "✕"
            textSize = 18f
            setTextColor(textDim)
            gravity = Gravity.CENTER
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(36), dp(36)))

        card.addView(header)

        // Slot cards
        val slotRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(12), 0, 0)
        }
        slotRow.addView(slotCard("fast"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val repusLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        repusLp.marginStart = dp(8)
        slotRow.addView(slotCard("repus"), repusLp)
        card.addView(slotRow)
        card.addView(TextView(ctx).apply {
            text = L.t(
                "Repus 8 GB RAM önerir; düşük RAM'de katman akışı yavaş çalışır.",
                "Repus recommends 8 GB RAM; layer streaming is slow on low RAM."
            )
            setTextColor(textDim)
            textSize = 9.5f
            setPadding(dp(2), dp(6), dp(2), 0)
        })
        paintSlots()

        // Access notice
        if (!hasAllFiles) {
            val notice = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = round(surface, 16)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(14)
            notice.addView(TextView(ctx).apply {
                text = L.t("Otomatik tarama için erişim", "Access for automatic scanning")
                setTextColor(textMain)
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            })
            notice.addView(TextView(ctx).apply {
                text = L.t(
                    "GGUF dosyalarını kendiliğinden bulmak için tüm dosyalara " +
                        "erişim izni ver. Tek seferlik ayar.",
                    "Allow all-files access so GGUF files are found automatically. " +
                        "This is a one-time setting."
                )
                setTextColor(textDim)
                textSize = 12f
                setPadding(0, dp(4), 0, dp(8))
            })
            notice.addView(TextView(ctx).apply {
                text = L.t("İZİN VER", "ALLOW")
                setTextColor(accent)
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(0, dp(4), 0, 0)
                setOnClickListener { dialog.dismiss(); onGrantAll() }
            })
            card.addView(notice, lp)
        }

        // List
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }

        if (models.isEmpty()) {
            list.addView(TextView(ctx).apply {
                text = L.t(
                    "GGUF dosyası yok. “Dosya aç” ile herhangi bir dosyayı " +
                        "seçebilir ya da klasör ekleyebilirsin.",
                    "No GGUF file. Use “Open file” to pick any file, or add a folder."
                )
                setTextColor(textDim)
                textSize = 13f
                setPadding(0, dp(10), 0, dp(10))
            })
        }

        models.forEach { m ->
            val isFast = slotFast == m.name
            val isRepus = slotRepus == m.name
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = if (m.name == selectedName)
                    roundStroke(surface2, accent, 16) else round(surface, 16)
                isClickable = true
                isLongClickable = true
            }
            val rowLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            rowLp.topMargin = dp(8)

            val badges = when {
                isFast && isRepus -> "  ·  " + shortSlotLabel("fast") + " + Repus"
                isFast -> "  ·  " + shortSlotLabel("fast")
                isRepus -> "  ·  Repus"
                else -> ""
            }
            val title = TextView(ctx).apply {
                text = (if (m.name == selectedName && m.valid) "✓ " else "") + m.name + badges
                setTextColor(if (m.valid) textMain else errorColor)
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val meta = TextView(ctx).apply {
                text = m.metaLine
                setTextColor(textDim)
                textSize = 12f
                setPadding(0, dp(2), 0, 0)
            }
            val where = TextView(ctx).apply {
                text = m.sourceLabel + if (m.valid) L.t(" · uzun bas: yönet", " · long-press: manage") else ""
                setTextColor(Color.parseColor("#5F6D7E"))
                textSize = 10f
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(title)
            row.addView(meta)
            row.addView(where)
            row.setOnClickListener {
                if (!m.valid) return@setOnClickListener
                dialog.dismiss()
                onSelect(m)
            }
            row.setOnLongClickListener {
                manageDialog(m)
                true
            }
            list.addView(row, rowLp)
        }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            addView(list)
        }
        val scrollLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        scrollLp.topMargin = dp(6)
        card.addView(scroll, scrollLp)

        // Primary action
        val openFile = TextView(ctx).apply {
            text = L.t("Dosya aç…", "Open file…")
            setTextColor(Color.parseColor("#08130C"))
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = round(accent, 16)
            setOnClickListener { dialog.dismiss(); onOpenFile() }
        }
        val openLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
        )
        openLp.topMargin = dp(14)
        card.addView(openFile, openLp)

        // Secondary actions
        val secondary = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        secondary.addView(TextView(ctx).apply {
            text = if (hasFolder) L.t("Klasörü değiştir", "Change folder") else L.t("Klasör ekle", "Add folder")
            setTextColor(textDim)
            textSize = 13f
            setPadding(0, dp(8), dp(18), dp(8))
            setOnClickListener { dialog.dismiss(); onAddFolder() }
        })
        secondary.addView(TextView(ctx).apply {
            text = L.t("Yeniden tara", "Rescan")
            setTextColor(textDim)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { dialog.dismiss(); onChanged() }
        })
        card.addView(secondary)

        val wrap = FrameLayout(ctx).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        wrap.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        dialog.setContentView(wrap)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { onDismiss() }
    }

    fun dismiss() = dialog.dismiss()

    fun show() {
        dialog.show()
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }
}
