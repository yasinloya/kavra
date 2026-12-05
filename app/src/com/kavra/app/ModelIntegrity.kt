package com.kavra.app

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * SHA-256 fingerprints for GGUF files.
 *
 * The first time a model is loaded its hash is recorded. Later loads compare
 * against that hash; a replaced or truncated file is reported instead of
 * silently being treated as the same model. Hashing is cached by size+mtime so
 * it runs once per file version, not on every launch.
 */
object ModelIntegrity {

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)

    fun expected(ctx: Context, name: String): String? =
        prefs(ctx).getString("hash_expected_$name", null)

    fun cached(ctx: Context, file: File): String? {
        val raw = prefs(ctx).getString("hash_cache_${file.name}", null) ?: return null
        val parts = raw.split("|")
        if (parts.size != 3) return null
        return if (parts[0] == file.length().toString() &&
            parts[1] == file.lastModified().toString()
        ) parts[2] else null
    }

    /**
     * Returns (expectedBefore, currentHash). Records the expected hash on the
     * first run. Reuses the cached hash when size and mtime are unchanged.
     */
    fun ensure(ctx: Context, file: File): Pair<String?, String> {
        val exp = expected(ctx, file.name)
        val cached = cached(ctx, file)
        if (cached != null) return exp to cached
        val hash = sha256(file)
        prefs(ctx).edit()
            .putString(
                "hash_cache_${file.name}",
                "${file.length()}|${file.lastModified()}|$hash"
            )
            .apply()
        if (exp == null) {
            prefs(ctx).edit().putString("hash_expected_${file.name}", hash).apply()
        }
        return exp to hash
    }

    /** True when the active model still matches its recorded fingerprint. */
    fun activeMatches(ctx: Context, store: ModelStore): Boolean {
        val name = store.slot(store.activeSlot()) ?: return true
        val exp = expected(ctx, name) ?: return true
        val file = File(store.modelsDir, name)
        if (!file.exists() || !file.isFile) return true
        val cached = cached(ctx, file) ?: return false
        return cached == exp
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
