package com.kavra.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

data class ModelEntry(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val valid: Boolean,
    val arch: String = "",
    val contextLength: String = "",
    val quant: String = "",
    val localFile: File? = null,
    val vocabSize: Int = 0,
    val blockCount: Int = 0,
    val tensorCount: Int = 0,
    val splitCount: Int = 0
) {
    val sourceLabel: String
        get() = when {
            localFile == null -> "içe aktarılmış kopya"
            localFile.parentFile?.absolutePath == null -> ""
            localFile.parentFile!!.absolutePath.endsWith("/models") -> "uygulama deposu"
            else -> localFile.parent ?: ""
        }

    val metaLine: String
        get() {
            if (!valid) return "geçersiz GGUF"
            val parts = ArrayList<String>()
            if (arch.isNotEmpty()) parts.add(arch)
            if (quant.isNotEmpty()) parts.add(quant)
            if (blockCount > 0) parts.add("$blockCount katman")
            if (vocabSize > 0) parts.add("$vocabSize vocab")
            if (contextLength.isNotEmpty()) parts.add("bağlam $contextLength")
            if (splitCount > 1) parts.add("$splitCount parça")
            parts.add("${sizeBytes / (1024 * 1024)} MB")
            return parts.joinToString(" · ")
        }
}

class ModelStore(private val ctx: Context) {

    private val prefs = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
    private val cacheFile = File(ctx.filesDir, "model_cache2.txt")
    private val cache = HashMap<String, Map<String, String>>()

    val modelsDir: File = File(ctx.filesDir, "models").apply { mkdirs() }

    var folderUri: Uri?
        get() = prefs.getString(KEY_FOLDER, null)?.let { Uri.parse(it) }
        set(value) {
            val old = folderUri
            prefs.edit().apply {
                if (value == null) remove(KEY_FOLDER) else putString(KEY_FOLDER, value.toString())
            }.apply()
            if (old != null && old != value) {
                try {
                    ctx.contentResolver.releasePersistableUriPermission(
                        old, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
            }
        }

    var lastName: String?
        get() = prefs.getString(KEY_LAST, null)
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_LAST) else putString(KEY_LAST, value)
        }.apply()

    /** A named model slot ("fast", "repus"); value is the file name. */
    fun slot(name: String): String? = prefs.getString("slot_$name", null)

    fun setSlot(name: String, fileName: String?) {
        prefs.edit().apply {
            if (fileName == null) remove("slot_$name") else putString("slot_$name", fileName)
        }.apply()
    }

    fun activeSlot(): String = prefs.getString("active_slot", "fast") ?: "fast"

    fun setActiveSlot(name: String) {
        prefs.edit().putString("active_slot", name).apply()
    }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasFolderPermission(): Boolean {
        val u = folderUri ?: return false
        return ctx.contentResolver.persistedUriPermissions.any {
            it.uri == u && it.isReadPermission
        }
    }

    /** Folder models + app-private models, deduplicated by file name (local wins). */
    fun scan(): List<ModelEntry> {
        loadCache()
        val out = LinkedHashMap<String, ModelEntry>()

        val tree = folderUri
        if (tree != null) {
            val docId = try {
                DocumentsContract.getTreeDocumentId(tree)
            } catch (_: Exception) {
                null
            }
            if (docId != null) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                ctx.contentResolver.query(children, projection, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        if (!name.lowercase().endsWith(".gguf")) continue
                        val mime = c.getString(4)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        val size = c.getLong(2)
                        if (size < MIN_SIZE) continue
                        val mtime = c.getLong(3)
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        out[name] = buildEntry(uri, name, size, mtime, null)
                    }
                }
            }
        }

        if (hasAllFilesAccess()) scanShared(out)

        modelsDir.listFiles()?.forEach { f ->
            if (!f.isFile || !f.name.lowercase().endsWith(".gguf")) return@forEach
            if (f.length() < MIN_SIZE) return@forEach
            out[f.name] = buildEntry(
                Uri.fromFile(f), f.name, f.length(), f.lastModified(), f
            )
        }

        saveCache()
        return out.values.sortedBy { it.name.lowercase() }
    }

    /** Walks shared storage (needs all-files access) and collects .gguf files. */
    private fun scanShared(out: MutableMap<String, ModelEntry>) {
        val root = Environment.getExternalStorageDirectory() ?: return
        val stack = ArrayList<Pair<File, Int>>()
        stack.add(root to 0)
        var visitedDirs = 0
        val skipNames = setOf("Android", "LOST.DIR", ".thumbnails", ".trashed")

        while (stack.isNotEmpty() && visitedDirs < 6000) {
            val (dir, depth) = stack.removeAt(stack.size - 1)
            visitedDirs++
            val kids = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue
            for (f in kids) {
                if (f.isDirectory) {
                    if (depth < 5 && !f.isHidden && f.name !in skipNames) {
                        stack.add(f to depth + 1)
                    }
                } else if (f.name.lowercase().endsWith(".gguf") && f.length() >= MIN_SIZE) {
                    out[f.name] = buildEntry(
                        Uri.fromFile(f), f.name, f.length(), f.lastModified(), f
                    )
                }
            }
        }
    }

    fun describe(file: File): ModelEntry =
        buildEntry(Uri.fromFile(file), file.name, file.length(), file.lastModified(), file)

    /**
     * Structural checks shared by every load path. This is what turns a random
     * `.gguf` file into a clear error instead of a native crash. The tokenizer
     * vocabulary is fixed at 16384 by `train_tokenizer.py`; a different vocab
     * cannot be used with Kavra/Repus prompts.
     */
    fun formatProblem(entry: ModelEntry): String? = when {
        !entry.valid -> L.t(
            "Dosya geçerli bir GGUF değil (başlık okunamadı).",
            "The file is not a valid GGUF (header could not be read)."
        )
        entry.sizeBytes < 50L * 1024 * 1024 -> L.t(
            "Dosya çok küçük (${entry.sizeBytes / (1024 * 1024)} MB); model değil, test GGUF'u olabilir.",
            "File is too small (${entry.sizeBytes / (1024 * 1024)} MB); it may be a test GGUF, not a model."
        )
        entry.arch.lowercase() != "llama" -> L.t(
            "Mimari '${entry.arch}'; llama bekleniyor.",
            "Architecture '${entry.arch}'; expected llama."
        )
        entry.vocabSize != 16384 -> L.t(
            "Sözlük ${entry.vocabSize} token; 16384 bekleniyor (Kavra tokenizer).",
            "Vocabulary ${entry.vocabSize} tokens; expected 16384 (Kavra tokenizer)."
        )
        entry.blockCount !in 16..64 -> L.t(
            "Katman sayısı ${entry.blockCount}; 16–64 aralığında olmalı.",
            "Layer count ${entry.blockCount}; must be in 16–64."
        )
        else -> null
    }

    /**
     * Slot-aware check. Kavra Fast is the current 24-layer 650M model; Repus
     * accepts 16–64 layers until its 1.5B config is frozen.
     */
    fun slotProblem(entry: ModelEntry, slot: String = activeSlot()): String? {
        formatProblem(entry)?.let { return it }
        if (slot == "fast" && entry.blockCount != 24) {
            return L.t(
                "Kavra Fast 24 katman bekliyor; dosyada ${entry.blockCount} katman var.",
                "Kavra Fast expects 24 layers; this file has ${entry.blockCount}."
            )
        }
        return null
    }

    fun describeValid(file: File): Pair<ModelEntry, String?> {
        val entry = describe(file)
        return entry to slotProblem(entry)
    }

    fun materialize(entry: ModelEntry): File {
        entry.localFile?.let { return it }
        val target = File(modelsDir, safeName(entry.name))
        if (target.exists() && target.length() == entry.sizeBytes) return target
        val tmp = File(modelsDir, target.name + ".part")
        ctx.contentResolver.openInputStream(entry.uri)?.use { ins ->
            tmp.outputStream().use { outs -> ins.copyTo(outs) }
        } ?: throw IllegalStateException("dosya açılamadı")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }

    fun importFromUri(uri: Uri): File {
        val name = queryName(uri) ?: "model.gguf"
        val target = File(modelsDir, safeName(name))
        val tmp = File(modelsDir, target.name + ".part")
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            tmp.outputStream().use { outs -> ins.copyTo(outs) }
        } ?: throw IllegalStateException("dosya açılamadı")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }

    fun rememberPermission(uri: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        folderUri = uri
    }

    private fun queryName(uri: Uri): String? {
        return try {
            ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun safeName(raw: String): String {
        var n = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_', '.')
        if (n.isEmpty()) n = "model"
        if (n.length > 80) n = n.take(80)
        if (!n.lowercase().endsWith(".gguf")) n += ".gguf"
        return n
    }

    private fun buildEntry(
        uri: Uri, name: String, size: Long, mtime: Long, local: File?
    ): ModelEntry {
        val key = "$uri|$size|$mtime"
        val meta = cache[key] ?: try {
            val m = ctx.contentResolver.openInputStream(uri)?.use { ins ->
                Gguf.read(BufferedInputStream(ins, 64 * 1024))
            } ?: emptyMap()
            if (m.isEmpty()) emptyMap() else m.also { cache[key] = it }
        } catch (_: Exception) {
            emptyMap()
        }
        val arch = meta["general.architecture"] ?: ""
        val ctxLen = if (arch.isNotEmpty()) meta["$arch.context_length"] ?: "" else ""
        val blocks = meta["$arch.block_count"]?.toIntOrNull() ?: 0
        val vocab = meta["vocab_size"]?.toIntOrNull() ?: 0
        val tensors = meta["tensor_count"]?.toIntOrNull() ?: 0
        val splits = meta["split_count"]?.toIntOrNull() ?: 1
        return ModelEntry(
            uri = uri,
            name = name,
            sizeBytes = size,
            valid = meta.isNotEmpty() && arch.isNotEmpty() && blocks > 0,
            arch = arch,
            contextLength = ctxLen,
            quant = quantName(meta["general.file_type"]),
            localFile = local,
            vocabSize = vocab,
            blockCount = blocks,
            tensorCount = tensors,
            splitCount = splits
        )
    }

    // ---- tiny persistent metadata cache ----

    private fun loadCache() {
        if (cache.isNotEmpty()) return
        try {
            if (cacheFile.exists()) {
                cacheFile.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size >= 5) {
                        val m = HashMap<String, String>()
                        if (p[1].isNotEmpty()) m["general.architecture"] = p[1]
                        if (p[2].isNotEmpty()) m["general.file_type"] = p[2]
                        if (p[1].isNotEmpty() && p[3].isNotEmpty()) m["${p[1]}.context_length"] = p[3]
                        if (p.size >= 7 && p[5].isNotEmpty()) m["${p[1]}.block_count"] = p[5]
                        if (p.size >= 7 && p[6].isNotEmpty()) m["vocab_size"] = p[6]
                        if (p.size >= 8 && p[7].isNotEmpty()) m["tensor_count"] = p[7]
                        if (p.size >= 9 && p[8].isNotEmpty()) m["split_count"] = p[8]
                        cache[p[0]] = m
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveCache() {
        try {
            cacheFile.bufferedWriter().use { w ->
                cache.forEach { (k, v) ->
                    val arch = v["general.architecture"] ?: ""
                    w.write(
                        k + "\t" + arch +
                            "\t" + (v["general.file_type"] ?: "") +
                            "\t" + (v[if (arch.isNotEmpty()) "$arch.context_length" else ""] ?: "") +
                            "\t" + (v["general.name"] ?: "") +
                            "\t" + (v[if (arch.isNotEmpty()) "$arch.block_count" else ""] ?: "") +
                            "\t" + (v["vocab_size"] ?: "") +
                            "\t" + (v["tensor_count"] ?: "") +
                            "\t" + (v["split_count"] ?: "")
                    )
                    w.newLine()
                }
            }
        } catch (_: Exception) {
        }
    }

    fun flushCache() = saveCache()

    /** Deletes a model that lives in the app-private store. */
    fun delete(entry: ModelEntry): String? {
        val f = entry.localFile ?: return "Bu dosya salt okunur (uygulama deposunda değil)"
        if (f.parentFile?.absolutePath != modelsDir.absolutePath) {
            return "Yalnızca uygulama deposundaki modeller silinebilir"
        }
        if (!f.delete() && f.exists()) return "Dosya silinemedi"
        listOf("fast", "repus").forEach { if (slot(it) == entry.name) setSlot(it, null) }
        if (lastName == entry.name) lastName = null
        cache.keys.removeAll { it.startsWith(entry.uri.toString() + "|") }
        saveCache()
        return null
    }

    /** Renames a model in the app-private store; returns the new entry. */
    fun rename(entry: ModelEntry, rawName: String): Pair<ModelEntry?, String?> {
        val f = entry.localFile ?: return null to "Bu dosya salt okunur (uygulama deposunda değil)"
        if (f.parentFile?.absolutePath != modelsDir.absolutePath) {
            return null to "Yalnızca uygulama deposundaki modeller yeniden adlandırılabilir"
        }
        val target = File(modelsDir, safeName(rawName))
        if (target.absolutePath == f.absolutePath) return entry to null
        if (target.exists()) return null to "Bu isimde bir model zaten var"
        if (!f.renameTo(target)) return null to "Dosya yeniden adlandırılamadı"
        listOf("fast", "repus").forEach { if (slot(it) == entry.name) setSlot(it, target.name) }
        if (lastName == entry.name) lastName = target.name
        cache.keys.removeAll { it.startsWith(entry.uri.toString() + "|") }
        saveCache()
        return describe(target) to null
    }

    companion object {
        private const val KEY_FOLDER = "folder_uri"
        private const val KEY_LAST = "last_model"
        private const val MIN_SIZE = 20L * 1024 * 1024

        fun quantName(ft: String?): String = when (ft) {
            "0" -> "F32"; "1" -> "F16"; "2" -> "Q4_0"; "3" -> "Q4_1"
            "7" -> "Q8_0"; "8" -> "Q5_0"; "9" -> "Q5_1"
            "10" -> "Q2_K"; "11" -> "Q3_K_S"; "12" -> "Q3_K_M"; "13" -> "Q3_K_L"
            "14" -> "Q4_K_S"; "15" -> "Q4_K_M"; "16" -> "Q5_K_S"; "17" -> "Q5_K_M"
            "18" -> "Q6_K"; null, "" -> ""; else -> "tür $ft"
        }
    }
}

/** Streaming GGUF metadata reader: reads only the header, never the tensors. */
object Gguf {

    private val KEEP = setOf(
        "general.architecture", "general.name", "general.file_type",
        "general.quantization_version", "tokenizer.ggml.model"
    )

    fun read(ins: InputStream): Map<String, String> {
        val r = Reader(ins)
        val magic = ByteArray(4)
        r.readFully(magic)
        if (String(magic, Charsets.US_ASCII) != "GGUF") return emptyMap()
        val version = r.u32()
        if (version < 2 || version > 3) return emptyMap()
        val tensorCount = r.u64()
        val kvCount = r.u64()
        if (tensorCount <= 0 || tensorCount > 100_000) return emptyMap()
        if (kvCount < 0 || kvCount > 4096) return emptyMap()

        val out = HashMap<String, String>()
        out["tensor_count"] = tensorCount.toString()
        var i = 0L
        while (i < kvCount) {
            val key = r.string() ?: break
            val type = r.u32().toInt()
            var value: String? = null
            when (type) {
                8 -> value = r.string()
                9 -> {
                    val n = r.skipArray()
                    if (key == "tokenizer.ggml.tokens") out["vocab_size"] = n.toString()
                }
                else -> value = r.scalar(type)
            }
            val wanted = key in KEEP || key.endsWith(".context_length") ||
                key.endsWith(".embedding_length") || key.endsWith(".block_count") ||
                key == "general.name" || key == "split.count"
            if (wanted && value != null) {
                out[key] = value
                if (key == "split.count") out["split_count"] = value
            }
            i++
        }
        val arch = out["general.architecture"]
        if (arch != null) out["ctx"] = out["$arch.context_length"] ?: ""
        return out
    }

    private class Reader(private val ins: InputStream) {
        private val buf = ByteArray(1)

        fun readFully(b: ByteArray) {
            var off = 0
            while (off < b.size) {
                val n = ins.read(b, off, b.size - off)
                if (n < 0) throw EOFException()
                off += n
            }
        }

        fun u8(): Int {
            readFully(buf)
            return buf[0].toInt() and 0xFF
        }

        fun u16(): Long {
            val b = ByteArray(2); readFully(b)
            return ((b[0].toLong() and 0xFF) or ((b[1].toLong() and 0xFF) shl 8))
        }

        fun u32(): Long {
            val b = ByteArray(4); readFully(b)
            var v = 0L
            for (i in 0..3) v = v or ((b[i].toLong() and 0xFF) shl (8 * i))
            return v
        }

        fun u64(): Long {
            val b = ByteArray(8); readFully(b)
            var v = 0L
            for (i in 0..7) v = v or ((b[i].toLong() and 0xFF) shl (8 * i))
            return v
        }

        fun string(): String? {
            val len = u64()
            if (len < 0 || len > 4_000_000) return null
            val b = ByteArray(len.toInt())
            readFully(b)
            return String(b, Charsets.UTF_8)
        }

        fun scalar(type: Int): String? = when (type) {
            0 -> u8().toString()
            1 -> (u8().toByte()).toString()
            2 -> u16().toString()
            3 -> (u16().toShort()).toString()
            4 -> u32().toString()
            5 -> (u32().toInt()).toString()
            6 -> Float.fromBits((u32()).toInt()).toString()
            7 -> if (u8() != 0) "true" else "false"
            10 -> u64().toString()
            11 -> u64().toString()
            12 -> Double.fromBits(u64()).toString()
            else -> null
        }

        fun skip(n: Long) {
            var left = n
            val b = ByteArray(64 * 1024)
            while (left > 0) {
                val n2 = ins.read(b, 0, minOf(left, b.size.toLong()).toInt())
                if (n2 < 0) throw EOFException()
                left -= n2
            }
        }

        fun skipArray(): Long {
            val elem = u32().toInt()
            val count = u64()
            if (count < 0 || count > 50_000_000) throw EOFException()
            when (elem) {
                8 -> {
                    var i = 0L
                    while (i < count) {
                        val len = u64()
                        if (len < 0) throw EOFException()
                        skip(len)
                        i++
                    }
                }
                else -> {
                    val size = when (elem) {
                        0, 1, 7 -> 1L
                        2, 3 -> 2L
                        4, 5, 6 -> 4L
                        10, 11, 12 -> 8L
                        else -> throw EOFException()
                    }
                    skip(count * size)
                }
            }
            return count
        }
    }
}
