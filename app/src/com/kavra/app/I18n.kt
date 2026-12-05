package com.kavra.app

import android.content.Context

/**
 * Minimal two-language layer. The app was written in Turkish first, so every
 * user-facing string is paired here instead of using Android resources.
 * Changing the language recreates the activity so all views are rebuilt.
 */
object L {
    var en: Boolean = false

    fun load(ctx: Context) {
        en = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
            .getString("lang", "tr") == "en"
    }

    fun t(tr: String, enText: String): String = if (en) enText else tr

    fun langName(): String = if (en) "English" else "Türkçe"
}
