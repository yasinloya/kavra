package com.kavra.app

interface TokenSink {
    fun onTokenBytes(bytes: ByteArray)
    fun onFinished(stats: String)
    fun onError(message: String)
}

object Llama {
    init {
        System.loadLibrary("kavra")
    }

    external fun nativeLoad(
        path: String, nCtx: Int, nThreads: Int, kvQ8: Boolean, lowRam: Boolean
    ): Long
    external fun nativeFree(handle: Long)
    external fun nativeStop(handle: Long)
    external fun nativeInfo(handle: Long): String
    external fun nativeBuildInfo(): String
    external fun nativeStats(): String
    external fun nativeCountTokens(handle: Long, text: String): Int
    external fun nativeContextSize(handle: Long): Int
    external fun nativeGenerate(
        handle: Long,
        roles: Array<String>,
        contents: Array<String>,
        maxTokens: Int,
        temp: Float,
        topP: Float,
        sink: TokenSink
    )
}

class KavraEngine {
    private var handle: Long = 0L
    var lastError: String? = null
        private set

    val ready: Boolean get() = handle != 0L

    fun load(
        path: String,
        nCtx: Int,
        threads: Int,
        kvQ8: Boolean = false,
        lowRam: Boolean = false
    ): String? {
        close()
        lastError = null
        return try {
            val h = Llama.nativeLoad(path, nCtx, threads, kvQ8, lowRam)
            if (h == 0L) {
                lastError = "yerel motor dosyayı açamadı"
                null
            } else {
                handle = h
                info()
            }
        } catch (t: Throwable) {
            lastError = (t.message ?: t.javaClass.simpleName)
            null
        }
    }

    fun info(): String = if (handle == 0L) "" else Llama.nativeInfo(handle)

    /** Native RSS/PSS/HWM, e.g. "RSS 420 MB · PSS 400 MB · tepe 460 MB". */
    fun stats(): String = try {
        Llama.nativeStats()
    } catch (_: Throwable) {
        ""
    }

    /** Token count of a text; -1 when no model is loaded. */
    fun countTokens(text: String): Int =
        if (handle == 0L) -1 else Llama.nativeCountTokens(handle, text)

    /** Loaded context window (e.g. 2048 or 4096). */
    fun contextSize(): Int =
        if (handle == 0L) 0 else Llama.nativeContextSize(handle)

    fun generate(
        roles: Array<String>,
        contents: Array<String>,
        maxTokens: Int,
        temp: Float,
        topP: Float,
        sink: TokenSink
    ): Boolean {
        if (handle == 0L) return false
        Llama.nativeGenerate(handle, roles, contents, maxTokens, temp, topP, sink)
        return true
    }

    fun stop() {
        if (handle != 0L) Llama.nativeStop(handle)
    }

    fun close() {
        if (handle != 0L) {
            Llama.nativeFree(handle)
            handle = 0L
        }
    }
}
