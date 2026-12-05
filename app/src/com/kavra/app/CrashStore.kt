package com.kavra.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last uncaught exception so the troubleshoot screen can report it.
 * The previous handler is always called, so Android's normal crash flow is
 * preserved.
 */
object CrashStore {

    @Volatile
    private var installed = false

    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val body = buildString {
                    append(stamp).append('\n')
                    append("thread=").append(thread.name).append('\n')
                    append(error.javaClass.name).append(": ")
                    append(error.message ?: "").append('\n')
                    error.stackTrace.take(60).forEach {
                        append("  at ").append(it.toString()).append('\n')
                    }
                    var cause = error.cause
                    var depth = 0
                    while (cause != null && depth < 3) {
                        append("caused by ").append(cause.javaClass.name)
                        append(": ").append(cause.message ?: "").append('\n')
                        cause = cause.cause
                        depth++
                    }
                }
                file(app).writeText(body)
            } catch (_: Throwable) {
                // Crash reporting must never mask the real crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(ctx: Context): String? = try {
        val f = file(ctx)
        if (f.exists() && f.length() > 0) f.readText() else null
    } catch (_: Throwable) {
        null
    }

    fun clear(ctx: Context) {
        try {
            file(ctx).delete()
        } catch (_: Throwable) {
        }
    }
}
