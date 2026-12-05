package com.kavra.app

import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/**
 * Minimal Kaggle REST client (Basic auth, the same credentials as kaggle.json).
 * Only read-only calls are used: credential check and notebook status.
 */
class KaggleClient(private val username: String, private val apiKey: String) {

    data class Response(val code: Int, val body: String) {
        val ok: Boolean get() = code in 200..299
    }

    /** One parsed training log line. */
    data class Progress(
        val step: Int,
        val totalSteps: Int,
        val tokens: Double,
        val loss: Double,
        val tps: Int
    ) {
        /** train.py is told to stop 10.5 h after it starts. */
        val sessionRemainingSec: Double
            get() = if (tps > 0) (10.5 * 3600.0) - (tokens * 1_000_000.0 / tps) else 0.0
    }

    private fun authHeader(): String {
        // New Kaggle access tokens (KGAT_...) use Bearer; legacy kaggle.json
        // keys use Basic auth with the username.
        if (apiKey.startsWith("KGAT_")) return "Bearer $apiKey"
        val raw = "$username:$apiKey".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun get(path: String): Response {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://www.kaggle.com/api/v1$path").openConnection() as HttpURLConnection)
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.setRequestProperty("Authorization", authHeader())
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            Response(code, body)
        } catch (t: Throwable) {
            Response(-1, t.message ?: t.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Lists one kernel of the user; 200 means the credentials are valid. */
    fun testCredentials(): Response =
        get("/kernels/list?user=${URLEncoder.encode(username, "UTF-8")}&pageSize=1")

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    /**
     * Reads the live log stream briefly and parses the most recent
     * `step=... tokens=... loss=... tps=...` line.
     */
    fun liveProgress(slug: String): Pair<Progress?, String> {
        val parts = slug.trim().trim('/').split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) {
            return null to "notebook slug 'owner/kernel' biçiminde olmalı"
        }
        var conn: HttpURLConnection? = null
        var lastLine: String? = null
        try {
            val url = URL(
                "https://www.kaggle.com/api/v1/kernels/logs/stream/" +
                    enc(parts[0]) + "/" + enc(parts[1])
            )
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 12000
            conn.readTimeout = 7000
            conn.setRequestProperty("Authorization", authHeader())
            conn.setRequestProperty("Accept", "text/event-stream")
            val reader = conn.inputStream.bufferedReader()
            val deadline = System.currentTimeMillis() + 7000
            while (System.currentTimeMillis() < deadline) {
                val line = reader.readLine() ?: break
                if (line.contains("step=") && line.contains("loss=")) lastLine = line
            }
        } catch (_: Throwable) {
            // A read timeout is the normal exit: the stream stays open.
        } finally {
            conn?.disconnect()
        }

        val line = lastLine ?: return null to "canlı log bulunamadı (eğitim çalışmıyor olabilir)"
        val step = Regex("""step=(\d+)/(\d+)""").find(line)
            ?: return null to "log satırı çözümlenemedi"
        val tok = Regex("""tokens=([\d.]+)([KMB])""").find(line)
        val loss = Regex("""loss=([-\d.]+)""").find(line)
        val tps = Regex("""tps=(\d+)""").find(line)
        val mult = when (tok?.groupValues?.get(2)) {
            "K" -> 1_000.0
            "B" -> 1_000_000_000.0
            else -> 1_000_000.0
        }
        val p = Progress(
            step = step.groupValues[1].toIntOrNull() ?: 0,
            totalSteps = step.groupValues[2].toIntOrNull() ?: 0,
            tokens = (tok?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0) * mult / 1_000_000.0,
            loss = loss?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0,
            tps = tps?.groupValues?.get(1)?.toIntOrNull() ?: 0
        )
        return p to ""
    }

    data class OutputFile(val name: String, val url: String, val size: Long)

    /** Lists the notebook output files. */
    fun listOutputs(slug: String): Pair<List<OutputFile>, String> {
        val clean = slug.trim().trim('/')
        val parts = clean.split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) {
            return emptyList<OutputFile>() to "notebook slug 'owner/kernel' biçiminde olmalı"
        }
        val r = get("/kernels/output?userName=${enc(parts[0])}&kernelSlug=${enc(parts[1])}")
        if (!r.ok) return emptyList<OutputFile>() to httpError(r)
        return try {
            val root = JSONObject(r.body)
            val arr = root.optJSONArray("files") ?: return emptyList<OutputFile>() to "çıktı listesi boş"
            val out = ArrayList<OutputFile>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("fileName").ifEmpty { o.optString("file_name") }
                val url = o.optString("url")
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    out.add(OutputFile(name, url, o.optLong("sizeBytes", o.optLong("size", 0))))
                }
            }
            out to ""
        } catch (t: Throwable) {
            emptyList<OutputFile>() to ("çıktı listesi okunamadı: " + (t.message ?: "?"))
        }
    }

    /**
     * Resumable download. `target.part` keeps the bytes received so far and a
     * `Range` request continues from there. Returns null on success, otherwise
     * a Turkish error message.
     */
    fun download(
        url: String,
        target: File,
        onProgress: (Long, Long) -> Unit
    ): String? {
        val part = File(target.absolutePath + ".part")
        target.parentFile?.mkdirs()
        var lastError = "bilinmeyen hata"
        for (attempt in 0 until 3) {
            var conn: HttpURLConnection? = null
            try {
                var offset = if (part.exists()) part.length() else 0L
                conn = (URL(url).openConnection() as HttpURLConnection)
                conn.requestMethod = "GET"
                conn.connectTimeout = 20000
                conn.readTimeout = 45000
                conn.instanceFollowRedirects = true
                if (offset > 0) conn.setRequestProperty("Range", "bytes=$offset-")
                val code = conn.responseCode
                if (code == 416) {
                    // Nothing left to fetch; the part file is already complete.
                    part.renameTo(target)
                    return null
                }
                if (code !in 200..299) {
                    lastError = "indirme HTTP $code"
                    if (code == 401 || code == 403) break
                    Thread.sleep(1500L * (attempt + 1))
                    continue
                }
                val append = code == 206 && offset > 0
                if (!append) offset = 0L
                val total = parseTotal(conn, offset)
                var done = offset
                conn.inputStream.use { ins ->
                    RandomAccessFile(part, "rw").use { raf ->
                        raf.seek(offset)
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (total > 0 && done != total) {
                    lastError = "eksik indirme: $done / $total bayt"
                    Thread.sleep(1000L * (attempt + 1))
                    continue
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                return null
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                Thread.sleep(1500L * (attempt + 1))
            } finally {
                conn?.disconnect()
            }
        }
        return lastError
    }

    private fun parseTotal(conn: HttpURLConnection, offset: Long): Long {
        val cr = conn.getHeaderField("Content-Range")
        if (cr != null) {
            val slash = cr.lastIndexOf('/')
            if (slash >= 0) cr.substring(slash + 1).trim().toLongOrNull()?.let { return it }
        }
        val len = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L
        return if (len > 0) len + offset else 0L
    }

    /** Picks the Q4_K_M (or first) GGUF from the notebook output. */
    fun downloadModel(
        slug: String,
        target: File,
        onProgress: (Long, Long) -> Unit
    ): Pair<File?, String> {
        val (files, err) = listOutputs(slug)
        if (err.isNotEmpty()) return null to err
        val gguf = files.filter { it.name.lowercase().endsWith(".gguf") }
        if (gguf.isEmpty()) return null to "Çıktıda .gguf yok (eğitim bitmemiş olabilir)"
        val pick = gguf.firstOrNull { it.name.contains("Q4_K_M", true) } ?: gguf.first()
        val name = pick.name.substringAfterLast('/')
        val dest = File(target.parentFile, name)
        val e = download(pick.url, dest, onProgress)
        return if (e == null) dest to "" else null to e
    }

    private fun httpError(r: Response): String = when (r.code) {
        -1 -> "İnternet yok: " + r.body
        401, 403 -> "Kaggle kimlik doğrulaması başarısız (API anahtarı)"
        404 -> "Notebook bulunamadı (slug yanlış olabilir)"
        else -> "Kaggle HTTP ${r.code}"
    }

    /** owner/kernel slug; returns raw status JSON. */
    fun kernelStatus(slug: String): Response {
        val clean = slug.trim().trim('/')
        val parts = clean.split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) {
            return Response(-1, "notebook slug 'owner/kernel' biçiminde olmalı")
        }
        val owner = URLEncoder.encode(parts[0].trim(), "UTF-8")
        val kernel = URLEncoder.encode(parts[1].trim(), "UTF-8")
        return get("/kernels/status?userName=$owner&kernelSlug=$kernel")
    }
}
