package com.kavra.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the Kaggle username and API key. The key is encrypted with an
 * Android Keystore AES-GCM key; the username stays in app-private prefs.
 */
object KaggleStore {
    private const val PREFS = "kaggle"
    private const val ALIAS = "kavra_kaggle_key"
    private const val KEY = "api_key"
    private const val USER = "username"
    private const val SLUG = "kernel_slug"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun username(ctx: Context): String = prefs(ctx).getString(USER, "") ?: ""

    fun kernelSlug(ctx: Context): String {
        val stored = prefs(ctx).getString(SLUG, "") ?: ""
        if (stored.isNotEmpty()) return stored
        val u = username(ctx)
        return if (u.isEmpty()) "" else "$u/kavra-code-650m"
    }

    fun apiKey(ctx: Context): String {
        val blob = prefs(ctx).getString(KEY, "") ?: ""
        if (blob.isEmpty()) return ""
        return try {
            decrypt(blob)
        } catch (_: Throwable) {
            ""
        }
    }

    fun save(ctx: Context, username: String, apiKey: String, slug: String) {
        val editor = prefs(ctx).edit().putString(USER, username.trim())
        editor.putString(SLUG, slug.trim())
        if (apiKey.isNotBlank()) {
            editor.putString(KEY, encrypt(apiKey.trim()))
        }
        editor.apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        } catch (_: Throwable) {
        }
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(body, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val parts = blob.split(":")
        if (parts.size != 2) return ""
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val body = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }
}
