package com.kavra.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest

/**
 * Soft device binding for the Kaggle panel.
 *
 * The app stores a fingerprint of the device it was first set up on. If the
 * app data is copied to another phone (backup, root, adb), the fingerprint no
 * longer matches and the Kaggle panel locks. This is a deterrent, not real
 * DRM: a modified build or a rooted device can remove it.
 *
 * Deliberately uses ANDROID_ID + Build fields + the signing certificate.
 * IMEI, serial number and phone number are never read.
 */
object DeviceGuard {

    private const val KEY = "device_bind_v1"
    private const val KEY_LABEL = "device_bind_label_v1"

    data class State(
        val bound: Boolean,
        val currentLabel: String,
        val storedLabel: String,
        val shortHash: String
    )

    fun currentLabel(): String =
        "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"

    /** Binds this device on first run; returns true when it matches. */
    fun ensure(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null)
        val current = currentHash(ctx)
        if (saved == null) {
            prefs.edit()
                .putString(KEY, current)
                .putString(KEY_LABEL, currentLabel())
                .apply()
            return true
        }
        return saved == current
    }

    fun isBound(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null) ?: return true
        return saved == currentHash(ctx)
    }

    fun state(ctx: Context): State {
        val prefs = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null)
        val storedLabel = prefs.getString(KEY_LABEL, null) ?: "-"
        val current = currentHash(ctx)
        return State(
            bound = saved == null || saved == current,
            currentLabel = currentLabel(),
            storedLabel = storedLabel,
            shortHash = current.take(12)
        )
    }

    private fun currentHash(ctx: Context): String {
        val androidId = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Throwable) {
            ""
        }
        val raw = listOf(
            androidId,
            Build.MANUFACTURER,
            Build.MODEL,
            Build.DEVICE,
            Build.BOARD,
            Build.HARDWARE,
            signingCert(ctx)
        ).joinToString("|")
        return sha256(raw)
    }

    private fun signingCert(ctx: Context): String {
        return try {
            val pm = ctx.packageManager
            val pkg = ctx.packageName
            val cert = if (Build.VERSION.SDK_INT >= 28) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                    .signatures?.firstOrNull()?.toByteArray()
            }
            if (cert == null) "" else sha256(cert)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun sha256(input: String): String = sha256(input.toByteArray(Charsets.UTF_8))

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
