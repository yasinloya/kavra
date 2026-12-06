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
        val tps: Int,
        val valLoss: Double? = null,
        val bestValLoss: Double? = null,
        val epoch: Double? = null,
        val corpusTokens: Long = 0L
    ) {
        /** train.py is told to stop 10.5 h after it starts. */
        val sessionRemainingSec: Double
            get() = if (tps > 0) (10.5 * 3600.0) - (tokens * 1_000_000.0 / tps) else 0.0
    }

    /** Final `metrics.json` written by training/train.py. */
    data class Metrics(
        val state: String,
        val step: Int,
        val totalSteps: Int,
        val tokens: Long,
        val loss: Double?,
        val valLoss: Double?,
        val bestVal: Double?,
        val epoch: Double?,
        val lr: Double?,
        val tps: Double?,
        val updatedAt: String,
        val valHistory: List<Pair<Int, Double>> = emptyList()
    )

    private fun authHeader(): String {
        // New Kaggle access tokens (KGAT_...) use Bearer; legacy kaggle.json
        // keys use Basic auth with the username.
        if (apiKey.startsWith("KGAT_")) return "Bearer $apiKey"
        val raw = "$username:$apiKey".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun get(path: String): Response =
        fetchUrl("https://www.kaggle.com/api/v1$path", "application/json")

    /** Raw GET for output download URLs returned by the Kaggle API. */
    fun fetchUrl(url: String, accept: String = "application/json"): Response {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection)
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.setRequestProperty("Authorization", authHeader())
            conn.setRequestProperty("Accept", accept)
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
        var lastValLine: String? = null
        var corpusTokens = 0L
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
                if (line.contains("val_loss=")) lastValLine = line
                if (line.contains("train_tokens")) {
                    val n = Regex("""train_tokens["']?\s*[:=]\s*(\d+)""")
                        .find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    if (n > corpusTokens) corpusTokens = n
                }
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
        val loss = Regex("""(?:^|\s)loss=([-\d.]+)""").find(line)
        val tps = Regex("""tps=(\d+)""").find(line)
        val mult = when (tok?.groupValues?.get(2)) {
            "K" -> 1_000.0
            "B" -> 1_000_000_000.0
            else -> 1_000_000.0
        }
        val tokensM = (tok?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0) * mult / 1_000_000.0
        val valLoss = lastValLine?.let {
            Regex("""(?:^|\s)val_loss=([-\d.]+)""").find(it)
                ?.groupValues?.get(1)?.toDoubleOrNull()
        }
        val bestVal = lastValLine?.let {
            Regex("""(?:^|\s)best_val=([-\d.]+)""").find(it)
                ?.groupValues?.get(1)?.toDoubleOrNull()
        }
        val epoch = lastValLine?.let {
            Regex("""(?:^|\s)epoch=([-\d.]+)""").find(it)
                ?.groupValues?.get(1)?.toDoubleOrNull()
        } ?: if (corpusTokens > 0) tokensM * 1_000_000.0 / corpusTokens else null
        val p = Progress(
            step = step.groupValues[1].toIntOrNull() ?: 0,
            totalSteps = step.groupValues[2].toIntOrNull() ?: 0,
            tokens = tokensM,
            loss = loss?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0,
            tps = tps?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            valLoss = valLoss,
            bestValLoss = bestVal,
            epoch = epoch,
            corpusTokens = corpusTokens
        )
        return p to ""
    }

    /** Output files sometimes carry only a name; build the documented URL. */
    private fun outputUrl(slug: String, file: OutputFile): String {
        if (file.url.startsWith("http")) return file.url
        if (file.url.startsWith("/")) return "https://www.kaggle.com" + file.url
        val clean = slug.trim().trim('/').split('/')
        if (clean.size == 2) {
            return "https://www.kaggle.com/api/v1/kernels/output/download/" +
                enc(clean[0]) + "/" + enc(clean[1]) + "/" + file.name
        }
        return "https://www.kaggle.com/api/v1/" + file.url
    }

    private data class CsvSummary(
        val valHistory: List<Pair<Int, Double>>,
        val lastLoss: Double?,
        val lastVal: Double?,
        val lastTokens: Long,
        val lastStep: Int,
        val bestVal: Double?
    )

    private fun parseMetricsCsv(body: String): CsvSummary? {
        val lines = body.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 2) return null
        val header = lines.first().split(',')
        val iStep = header.indexOf("step")
        val iLoss = header.indexOf("loss")
        val iVal = header.indexOf("val_loss")
        val iTokens = header.indexOf("tokens")
        if (iStep < 0 || iLoss < 0) return null
        val vals = ArrayList<Pair<Int, Double>>()
        var lastLoss: Double? = null
        var lastVal: Double? = null
        var lastTokens = 0L
        var lastStep = 0
        for (line in lines.drop(1)) {
            val c = line.split(',')
            val step = c.getOrNull(iStep)?.toIntOrNull() ?: continue
            lastStep = step
            val loss = c.getOrNull(iLoss)?.toDoubleOrNull()
            if (loss != null && loss > 0) lastLoss = loss
            if (iTokens >= 0) c.getOrNull(iTokens)?.toLongOrNull()?.let { lastTokens = it }
            val v = if (iVal >= 0) c.getOrNull(iVal)?.toDoubleOrNull() else null
            if (v != null && v > 0) {
                vals.add(step to v)
                lastVal = v
            }
        }
        return CsvSummary(
            valHistory = vals,
            lastLoss = lastLoss,
            lastVal = lastVal,
            lastTokens = lastTokens,
            lastStep = lastStep,
            bestVal = vals.minOfOrNull { it.second }
        )
    }

    /**
     * Reads `metrics.json` and `metrics.csv` from the finished notebook output.
     * While the kernel runs Kaggle does not expose output files, so a null
     * result only means "not published yet"; it is never replaced by a guessed
     * value. The CSV keeps the val_loss history that the final JSON overwrites.
     */
    fun trainingMetrics(slug: String): Pair<Metrics?, String> {
        val (files, err) = listOutputs(slug)
        if (err.isNotEmpty()) return null to err
        val jsonFile = files.firstOrNull {
            it.name.substringAfterLast('/').equals("metrics.json", ignoreCase = true) &&
                it.name.contains("stage", true)
        } ?: files.firstOrNull {
            it.name.substringAfterLast('/').equals("metrics.json", ignoreCase = true)
        }
        val csvFile = files.firstOrNull {
            it.name.substringAfterLast('/').equals("metrics.csv", ignoreCase = true) &&
                it.name.contains("stage", true)
        } ?: files.firstOrNull {
            it.name.substringAfterLast('/').equals("metrics.csv", ignoreCase = true)
        }
        if (jsonFile == null && csvFile == null) {
            return null to "Çıktıda metrics.json/metrics.csv yok (eğitim bitmemiş olabilir)"
        }

        var json: JSONObject? = null
        if (jsonFile != null) {
            val r = fetchUrl(outputUrl(slug, jsonFile))
            if (r.ok) {
                json = try {
                    JSONObject(r.body)
                } catch (_: Throwable) {
                    null
                }
            }
        }
        var csv: CsvSummary? = null
        if (csvFile != null) {
            val r = fetchUrl(outputUrl(slug, csvFile))
            if (r.ok) csv = parseMetricsCsv(r.body)
        }
        if (json == null && csv == null) {
            return null to "Metrik dosyaları okunamadı (HTTP/çözümleme hatası)"
        }

        val o = json
        val m = Metrics(
            state = o?.optString("state", "") ?: "",
            step = o?.optInt("step", 0) ?: (csv?.lastStep ?: 0),
            totalSteps = o?.optInt("total_steps", 0) ?: 0,
            tokens = o?.optLong("tokens", 0L)?.takeIf { it > 0 } ?: (csv?.lastTokens ?: 0L),
            loss = (o?.let { optDouble(it, "loss") } ?: csv?.lastLoss)?.takeIf { it > 0 },
            valLoss = (o?.let { optDouble(it, "val_loss") } ?: csv?.lastVal)?.takeIf { it > 0 },
            bestVal = (o?.let { optDouble(it, "best_val") } ?: csv?.bestVal)?.takeIf { it > 0 },
            epoch = o?.let { optDouble(it, "epoch") }?.takeIf { it > 0 },
            lr = o?.let { optDouble(it, "lr") },
            tps = o?.let { optDouble(it, "tokens_per_sec") },
            updatedAt = o?.optString("updated_at", "") ?: "",
            valHistory = csv?.valHistory ?: emptyList()
        )
        return m to ""
    }

    private fun optDouble(o: JSONObject, key: String): Double? =
        if (o.has(key) && !o.isNull(key)) o.optDouble(key) else null

    data class OutputFile(val name: String, val url: String, val size: Long)

    /** Lists the notebook output files, following the API page token. */
    fun listOutputs(slug: String): Pair<List<OutputFile>, String> {
        val clean = slug.trim().trim('/')
        val parts = clean.split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) {
            return emptyList<OutputFile>() to "notebook slug 'owner/kernel' biçiminde olmalı"
        }
        val out = ArrayList<OutputFile>()
        var token: String? = null
        var page = 0
        do {
            val path = "/kernels/output?userName=${enc(parts[0])}" +
                "&kernelSlug=${enc(parts[1])}&pageSize=200" +
                (token?.let { "&pageToken=${enc(it)}" } ?: "")
            val r = get(path)
            if (!r.ok) return emptyList<OutputFile>() to httpError(r)
            try {
                val root = JSONObject(r.body)
                val arr = root.optJSONArray("files")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("fileName").ifEmpty { o.optString("file_name") }
                        val url = o.optString("url")
                        if (name.isNotEmpty()) {
                            out.add(OutputFile(name, url, o.optLong("sizeBytes", o.optLong("size", 0))))
                        }
                    }
                }
                token = root.optString("nextPageToken").ifEmpty { null }
            } catch (t: Throwable) {
                return emptyList<OutputFile>() to ("çıktı listesi okunamadı: " + (t.message ?: "?"))
            }
            page++
        } while (token != null && page < 4)
        if (out.isEmpty()) return emptyList<OutputFile>() to "çıktı listesi boş"
        return out to ""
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

    /**
     * Picks the real model GGUF from the notebook output.
     *
     * A finished Kaggle notebook also contains llama.cpp's `ggml-vocab-*.gguf`
     * test files under `llama.cpp/`. Those are tiny tokenizer fixtures, not
     * models, so they are filtered out before ranking. The preferred pick is
     * the Q4_K_M artifact under `kavra/`; nothing is guessed or fabricated.
     */
    fun downloadModel(
        slug: String,
        target: File,
        onProgress: (Long, Long) -> Unit
    ): Pair<File?, String> {
        val (files, err) = listOutputs(slug)
        if (err.isNotEmpty()) return null to err

        val allGguf = files.filter { it.name.lowercase().endsWith(".gguf") }
        val models = allGguf.filter { isModelGguf(it.name) }
        if (models.isEmpty()) {
            val state = kernelState(slug)
            val extra = when (state) {
                "running", "queued" -> "Koşu hâlâ $state; GGUF bitince tekrar dene."
                "error" -> "Koşu hata ile bitti. " + (conversionHint(slug) ?: "Çıktıda model GGUF'u yok (convert/quant tamamlanmamış).")
                "complete" -> "Koşu tamamlandı ama çıktıda model GGUF'u yok; GGUF dönüşüm hücresi çalışmamış."
                else -> "Çıktıda model GGUF'u yok (eğitim/dönüşüm bitmemiş olabilir)."
            }
            val onlyTests = allGguf.isNotEmpty()
            val suffix = if (onlyTests) {
                "\nYalnızca llama.cpp test GGUF'ları bulundu (ggml-vocab-*); bunlar model değil."
            } else ""
            return null to (extra + suffix)
        }

        val pick = models.sortedWith(
            compareBy<OutputFile> { ggufRank(it.name) }.thenBy { it.name }
        ).first()
        val name = pick.name.substringAfterLast('/')
        val dest = File(target.parentFile, name)
        val e = download(outputUrl(slug, pick), dest, onProgress)
        return if (e == null) dest to "" else null to e
    }

    private fun isModelGguf(name: String): Boolean {
        val n = name.lowercase()
        if (!n.endsWith(".gguf")) return false
        if (n.contains("ggml-vocab")) return false
        if (n.contains("llama.cpp/")) return false
        if (n.contains("/build/")) return false
        return true
    }

    /** Lower is better: Kavra Q4_K_M, any Kavra GGUF, Q4_K_M, then anything. */
    private fun ggufRank(name: String): Int {
        val n = name.lowercase()
        val kavra = n.contains("kavra/")
        val q4 = n.contains("q4_k_m") || n.contains("q4-k-m")
        return when {
            kavra && q4 -> 0
            kavra -> 1
            q4 -> 2
            else -> 3
        }
    }

    private fun kernelState(slug: String): String {
        val r = kernelStatus(slug)
        if (!r.ok) return ""
        return try {
            JSONObject(r.body).optString("status", "")
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Short, factual hint from the kernel log when the run ended in `error`.
     * Only known conversion/quantisation failures are reported; an unknown log
     * returns null so the caller can show the generic message.
     */
    private fun conversionHint(slug: String): String? {
        val parts = slug.trim().trim('/').split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) return null
        var conn: HttpURLConnection? = null
        var hint: String? = null
        try {
            val url = URL(
                "https://www.kaggle.com/api/v1/kernels/logs/stream/" +
                    enc(parts[0]) + "/" + enc(parts[1])
            )
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 5000
            conn.setRequestProperty("Authorization", authHeader())
            conn.setRequestProperty("Accept", "text/event-stream")
            val reader = conn.inputStream.bufferedReader()
            val deadline = System.currentTimeMillis() + 7000
            while (System.currentTimeMillis() < deadline) {
                val line = reader.readLine() ?: break
                when {
                    line.contains("BPE pre-tokenizer was not recognized") ->
                        hint = "Neden: BPE pre-tokenizer tanınmadı (tokenizer hash'i llama.cpp'de yok)."
                    line.contains("FileNotFoundError") && line.contains("tokenizer.model") ->
                        hint = "Neden: dönüştürücü SentencePiece tokenizer.model arıyor; model ByteLevel BPE."
                    line.contains("NotImplementedError") ->
                        hint = "Neden: llama.cpp dönüştürücüsü bu tokenizer'ı desteklemiyor."
                    line.contains("llama-quantize: not found") ->
                        hint = "Neden: llama-quantize derlenmemiş."
                    line.contains("No space left on device") ->
                        hint = "Neden: Kaggle çalışma alanı doldu."
                }
            }
        } catch (_: Throwable) {
            // Log unavailable: return no hint instead of inventing one.
        } finally {
            conn?.disconnect()
        }
        return hint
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
