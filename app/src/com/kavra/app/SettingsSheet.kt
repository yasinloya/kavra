package com.kavra.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Chat settings: sampling parameters, system prompt and history cleanup.
 * Values are applied only when "Kaydet" is pressed.
 */
class SettingsSheet(
    private val ctx: Context,
    temp0: Float,
    topP0: Float,
    maxTokens0: Int,
    systemPrompt0: String,
    maxCtx0: Int,
    kvQ80: Boolean,
    lowRam0: String,
    private val modelLine: String,
    private val onSave: (Float, Float, Int, String, Int, Boolean, String) -> Unit,
    private val onClearChat: () -> Unit,
    private val onDismiss: () -> Unit
) {

    private val dialog = Dialog(ctx)

    private val bg = Color.parseColor("#151B23")
    private val surface = Color.parseColor("#1B2430")
    private val surface2 = Color.parseColor("#232E3C")
    private val accent = Color.parseColor("#4ADE80")
    private val textMain = Color.parseColor("#E8EEF6")
    private val textDim = Color.parseColor("#8A97A8")
    private val danger = Color.parseColor("#F87171")

    private var temp = temp0
    private var topP = topP0
    private var maxTokens = maxTokens0
    private var maxCtx = maxCtx0
    private var kvQ8 = kvQ80
    private var lowRam = lowRam0

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private lateinit var tempValue: TextView
    private lateinit var topPValue: TextView
    private lateinit var maxValue: TextView
    private lateinit var maxCtxValue: TextView
    private lateinit var kvValue: TextView
    private lateinit var lowRamValue: TextView

    private fun stepper(
        label: String,
        hint: String,
        get: () -> String,
        onMinus: () -> Unit,
        onPlus: () -> Unit,
        setValueView: (TextView) -> Unit
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        row.addView(TextView(ctx).apply {
            text = label
            setTextColor(textMain)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        if (hint.isNotEmpty()) {
            row.addView(TextView(ctx).apply {
                text = hint
                setTextColor(textDim)
                textSize = 11f
                setPadding(0, dp(2), 0, 0)
            })
        }

        val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val minus = TextView(ctx).apply {
            text = "−"
            textSize = 18f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            background = round(surface2, 12)
            setOnClickListener { onMinus() }
        }
        controls.addView(minus, LinearLayout.LayoutParams(dp(40), dp(34)))

        val value = TextView(ctx).apply {
            text = get()
            setTextColor(accent)
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        controls.addView(value, LinearLayout.LayoutParams(0, dp(34), 1f))
        setValueView(value)

        val plus = TextView(ctx).apply {
            text = "+"
            textSize = 18f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            background = round(surface2, 12)
            setOnClickListener { onPlus() }
        }
        controls.addView(plus, LinearLayout.LayoutParams(dp(40), dp(34)))

        row.addView(controls)
        return row
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)

    private fun toggleRow(
        label: String,
        hint: String,
        get: () -> String,
        onClick: () -> Unit,
        setValueView: (TextView) -> Unit
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
        }
        row.addView(TextView(ctx).apply {
            text = label
            setTextColor(textMain)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        row.addView(TextView(ctx).apply {
            text = hint
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, 0)
        })
        val value = TextView(ctx).apply {
            text = get()
            setTextColor(accent)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        row.addView(value)
        setValueView(value)
        row.setOnClickListener { onClick() }
        return row
    }

    init {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(bg, 24)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(ctx).apply {
            text = L.t("Ayarlar", "Settings")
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
            text = modelLine
            setTextColor(textDim)
            textSize = 11f
            setPadding(0, dp(2), 0, dp(10))
        })

        val scrollBody = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Language switcher: saves the preference and rebuilds the activity so
        // every view is recreated in the new language.
        val langRow = toggleRow(
            label = L.t("Dil", "Language"),
            hint = L.t("Uygulama dili; seçim hemen uygulanır", "App language; applied immediately"),
            get = { L.langName() },
            onClick = {
                val next = if (L.en) "tr" else "en"
                ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
                    .edit().putString("lang", next).apply()
                L.load(ctx)
                dialog.dismiss()
                (ctx as? android.app.Activity)?.recreate()
            },
            setValueView = { }
        )
        scrollBody.addView(langRow)

        val tempRow = stepper(
            label = L.t("Sıcaklık", "Temperature"),
            hint = L.t("Düşük = kararlı, yüksek = yaratıcı", "Low = stable, high = creative"),
            get = { fmt(temp) },
            onMinus = {
                temp = (temp - 0.1f).coerceIn(0f, 1.5f)
                tempValue.text = fmt(temp)
            },
            onPlus = {
                temp = (temp + 0.1f).coerceIn(0f, 1.5f)
                tempValue.text = fmt(temp)
            },
            setValueView = { tempValue = it }
        )
        scrollBody.addView(tempRow)

        val topPRow = stepper(
            label = "Top-p",
            hint = L.t("Örnekleme havuzu; 0.90 dengeli", "Sampling pool; 0.90 is balanced"),
            get = { fmt(topP) },
            onMinus = {
                topP = (topP - 0.05f).coerceIn(0.1f, 1.0f)
                topPValue.text = fmt(topP)
            },
            onPlus = {
                topP = (topP + 0.05f).coerceIn(0.1f, 1.0f)
                topPValue.text = fmt(topP)
            },
            setValueView = { topPValue = it }
        )
        val topPLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        topPLp.topMargin = dp(8)
        scrollBody.addView(topPRow, topPLp)

        val maxRow = stepper(
            label = L.t("Maks. cevap token", "Max answer tokens"),
            hint = L.t("Uzun cevaplar daha yavaş üretilir", "Longer answers generate slower"),
            get = { maxTokens.toString() },
            onMinus = {
                maxTokens = (maxTokens - 64).coerceIn(64, 2048)
                maxValue.text = maxTokens.toString()
            },
            onPlus = {
                maxTokens = (maxTokens + 64).coerceIn(64, 2048)
                maxValue.text = maxTokens.toString()
            },
            setValueView = { maxValue = it }
        )
        val maxLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        maxLp.topMargin = dp(8)
        scrollBody.addView(maxRow, maxLp)

        val ctxRow = stepper(
            label = L.t("Bağlam sınırı", "Context limit"),
            hint = L.t(
                "Modelin eğitim bağlamıyla sınırlanır; yüksek = daha çok RAM",
                "Limited by the model's training context; higher = more RAM"
            ),
            get = { maxCtx.toString() },
            onMinus = {
                maxCtx = (maxCtx - 512).coerceIn(512, 4096)
                maxCtxValue.text = maxCtx.toString()
            },
            onPlus = {
                maxCtx = (maxCtx + 512).coerceIn(512, 4096)
                maxCtxValue.text = maxCtx.toString()
            },
            setValueView = { maxCtxValue = it }
        )
        val ctxLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        ctxLp.topMargin = dp(8)
        scrollBody.addView(ctxRow, ctxLp)

        val kvRow = toggleRow(
            label = L.t("KV önbelleği", "KV cache"),
            hint = L.t(
                "Q8 yarısı kadar RAM kullanır (4096 bağlamda ~50 MB kazanç)",
                "Q8 uses half the RAM (~50 MB saved at 4096 context)"
            ),
            get = { if (kvQ8) "Q8_0" else "F16" },
            onClick = {
                kvQ8 = !kvQ8
                kvValue.text = if (kvQ8) "Q8_0" else "F16"
            },
            setValueView = { kvValue = it }
        )
        val kvLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        kvLp.topMargin = dp(8)
        scrollBody.addView(kvRow, kvLp)

        val lowRow = toggleRow(
            label = L.t("Katman akışı", "Layer streaming"),
            hint = L.t(
                "Otomatik: RAM yetmezse ağırlıkları katman katman diskten okur",
                "Auto: reads weights layer by layer from disk when RAM is short"
            ),
            get = {
                when (lowRam) {
                    "on" -> L.t("Açık", "On")
                    "off" -> L.t("Kapalı", "Off")
                    else -> L.t("Otomatik", "Auto")
                }
            },
            onClick = {
                lowRam = when (lowRam) {
                    "auto" -> "on"
                    "on" -> "off"
                    else -> "auto"
                }
                lowRamValue.text = when (lowRam) {
                    "on" -> L.t("Açık", "On")
                    "off" -> L.t("Kapalı", "Off")
                    else -> L.t("Otomatik", "Auto")
                }
            },
            setValueView = { lowRamValue = it }
        )
        val lowLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lowLp.topMargin = dp(8)
        scrollBody.addView(lowRow, lowLp)

        val promptBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(surface, 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val promptLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        promptLp.topMargin = dp(8)
        promptBox.addView(TextView(ctx).apply {
            text = L.t("Sistem istemi", "System prompt")
            setTextColor(textMain)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        val promptEdit = EditText(ctx).apply {
            setText(systemPrompt0)
            setTextColor(textMain)
            setHintTextColor(textDim)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 5
            background = null
            setPadding(0, dp(4), 0, 0)
        }
        promptBox.addView(promptEdit)
        scrollBody.addView(promptBox, promptLp)

        val scroll = ScrollView(ctx).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(scrollBody, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        card.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val clear = TextView(ctx).apply {
            text = L.t("Sohbeti temizle", "Clear chat")
            setTextColor(danger)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener {
                dialog.dismiss()
                onClearChat()
            }
        }
        card.addView(clear)

        val save = TextView(ctx).apply {
            text = L.t("Kaydet", "Save")
            setTextColor(Color.parseColor("#08130C"))
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = round(accent, 16)
            setOnClickListener {
                val prompt = promptEdit.text.toString().trim()
                dialog.dismiss()
                onSave(
                    temp, topP, maxTokens,
                    prompt.ifEmpty { DEFAULT_SYSTEM_PROMPT },
                    maxCtx, kvQ8, lowRam
                )
            }
        }
        val saveLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        )
        saveLp.topMargin = dp(10)
        card.addView(save, saveLp)

        val wrap = FrameLayout(ctx).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        wrap.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        dialog.setContentView(wrap)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { onDismiss() }
    }

    fun show() {
        dialog.show()
        dialog.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    fun dismiss() = dialog.dismiss()

    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "Sen Kavra'sın. Türkçe, kısa ve net cevap ver. Bilmediğin şeyi uydurma."
    }
}
