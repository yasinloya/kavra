package com.kavra.app

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.DocumentsContract
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** One troubleshoot finding. `status` is one of ok / warn / error / skip. */
data class CheckResult(
    val code: String,
    val section: String,
    val status: String,
    val title: String,
    val detail: String = "",
    val hint: String = "",
    val data: Map<String, String> = emptyMap()
)

data class TroubleshootReport(
    val checks: List<CheckResult>,
    val startedAt: Long,
    val durationMs: Long,
    val deepTest: String? = null
) {
    val errors: Int get() = checks.count { it.status == "error" }
    val warns: Int get() = checks.count { it.status == "warn" }
    val oks: Int get() = checks.count { it.status == "ok" }
    val skips: Int get() = checks.count { it.status == "skip" }

    /** ok / warn / error, in order of severity. */
    val result: String
        get() = when {
            errors > 0 -> "error"
            warns > 0 -> "warn"
            else -> "ok"
        }

    val summary: String
        get() = when {
            errors > 0 -> L.t("$errors sorun bulundu", "$errors issues found")
            warns > 0 -> L.t("$warns uyarı var", "$warns warnings")
            else -> L.t("Sorun bulunamadı", "No problems found")
        }
}

/**
 * Runs real, on-device checks. Nothing here is simulated: every value comes
 * from the device, the files on disk, the native engine or the Kaggle API.
 * Network checks are skipped when there is no connection.
 */
class TroubleshootRunner(
    private val ctx: Context,
    private val store: ModelStore,
    private val versionName: String,
    private val versionCode: Int,
    private val loadedModelInfo: String
) {

    private val prefs = ctx.getSharedPreferences("kavra", Context.MODE_PRIVATE)
    private var models: List<ModelEntry> = emptyList()
    private var scanned = false

    /** Scans the device once and reuses the result for every model check. */
    private fun ensureModels() {
        if (scanned) return
        scanned = true
        models = try {
            store.scan()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun run(
        includeNetwork: Boolean,
        onProgress: (Int, Int, String) -> Unit,
        onDone: (TroubleshootReport) -> Unit
    ) {
        val startedAt = System.currentTimeMillis()
        val checks = ArrayList<CheckResult>()
        val total = 20
        var index = 0

        fun step(label: String) {
            index++
            onProgress(index, total, label)
        }

        fun add(check: CheckResult) {
            checks.add(check)
        }

        onProgress(0, total, L.t("Modeller taranıyor…", "Scanning models…"))
        ensureModels()

        step("Uygulama ve ABI")
        add(guard("APP-ABI-001", SEC_APP, "Uygulama / ABI") { checkAbi() })

        step("Bellek")
        add(guard("APP-MEM-001", SEC_APP, "Bellek") { checkMemory() })

        step("Pil optimizasyonu")
        add(guard("APP-BATT-001", SEC_APP, "Pil optimizasyonu") { checkBattery() })

        step("Depolama izinleri")
        add(guard("APP-PERM-001", SEC_APP, "Depolama izinleri") { checkPermissions() })

        step(L.t("Boş alan", "Free space"))
        add(guard("APP-STORE-001", SEC_APP, L.t("Depolama alanı", "Storage")) { checkStorage() })

        step(L.t("Çökme kaydı", "Crash log"))
        add(guard("APP-CRASH-001", SEC_APP, L.t("Son çökme", "Last crash")) { checkCrash() })

        step(L.t("Sürüm", "Version"))
        add(guard("APP-BUILD-001", SEC_APP, L.t("Sürüm", "Version")) { checkBuild() })

        step("Cihaz bağlama")
        add(guard("APP-DEVICE-001", SEC_APP, "Cihaz bağlama") { checkDevice() })

        step(L.t("GGUF dosyaları", "GGUF files"))
        add(guard("MODEL-GGUF-001", SEC_MODEL, L.t("GGUF dosyaları", "GGUF files")) { checkModels() })

        step(L.t("Mimari ve sözlük", "Architecture and vocabulary"))
        add(guard("MODEL-ARCH-001", SEC_MODEL, L.t("Mimari ve sözlük", "Architecture and vocabulary")) { checkArchitecture() })

        step(L.t("Parçalı model", "Split model"))
        add(guard("MODEL-SPLIT-001", SEC_MODEL, L.t("Parçalı model", "Split model")) { checkSplits() })

        step(L.t("Model slotları", "Model slots"))
        add(guard("MODEL-SLOT-001", SEC_MODEL, L.t("Model slotları", "Model slots")) { checkSlots() })

        step("Model parmak izi")
        add(guard("MODEL-HASH-001", SEC_MODEL, "Model parmak izi") { checkModelHash() })

        step(L.t("Bağlam", "Context"))
        add(guard("MODEL-CTX-001", SEC_MODEL, L.t("Bağlam", "Context")) { checkContext() })

        step("mmap")
        add(guard("MODEL-MMAP-001", SEC_MODEL, "mmap") { checkMmap() })

        step("Motor bilgisi")
        add(guard("ENGINE-INFO-001", SEC_MODEL, "Motor") { checkEngine() })

        step(L.t("Ağ", "Network"))
        add(guard("NET-HTTP-001", SEC_NET, L.t("Ağ", "Network")) { checkNetwork(includeNetwork) })

        step("Kaggle bilgileri")
        add(guard("KGL-CRED-001", SEC_NET, "Kaggle bilgileri") { checkKaggleCreds() })

        step("Kaggle durumu")
        add(guard("KGL-STAT-001", SEC_NET, "Kaggle durumu") { checkKaggleStatus(includeNetwork) })

        step(L.t("Eğitim ilerlemesi", "Training progress"))
        add(guard("TRN-CACHE-001", SEC_TRN, L.t("Eğitim ilerlemesi", "Training progress")) { checkTrainingCache() })

        onDone(
            TroubleshootReport(
                checks = checks,
                startedAt = startedAt,
                durationMs = System.currentTimeMillis() - startedAt
            )
        )
    }

    // ---------------- device ----------------

    private fun checkAbi(): CheckResult {
        val abis = Build.SUPPORTED_ABIS.toList()
        val arm64 = abis.any { it == "arm64-v8a" }
        var libError = ""
        try {
            System.loadLibrary("kavra")
        } catch (t: Throwable) {
            libError = t.javaClass.simpleName + ": " + (t.message ?: "")
        }
        val cpu = try {
            File("/proc/cpuinfo").readText()
        } catch (_: Throwable) {
            ""
        }
        val dotprod = cpu.contains("asimddp")
        val i8mm = cpu.contains("i8mm")
        val data = linkedMapOf(
            "abis" to abis.joinToString(","),
            "dotprod" to dotprod.toString(),
            "i8mm" to i8mm.toString()
        )
        if (!arm64) {
            return CheckResult(
                "APP-ABI-001", SEC_APP, "error", L.t("64-bit ARM desteği yok", "No 64-bit ARM support"),
                "Desteklenen ABI: ${abis.joinToString(", ")}", L.t("Bu APK arm64-v8a cihaz içindir.", "This APK is for arm64-v8a devices."), data
            )
        }
        if (libError.isNotEmpty()) {
            return CheckResult(
                "APP-ABI-001", SEC_APP, "error", L.t("Yerel motor yüklenemedi", "Native engine failed to load"),
                libError, L.t("libkavra.so eksik ya da bozuk; APK'yı yeniden kur.", "libkavra.so is missing or broken; reinstall the APK."), data
            )
        }
        val detail = "arm64-v8a · dotprod ${if (dotprod) "var" else "yok"} · i8mm ${if (i8mm) "var" else "yok"}"
        if (!dotprod) {
            return CheckResult(
                "APP-ABI-001", SEC_APP, "warn", L.t("Yerel motor yüklendi", "Native engine loaded"),
                L.t("$detail (dotprod yok: çıkarım yavaş olabilir)", "$detail (no dotprod: inference may be slow)"), "", data
            )
        }
        return CheckResult("APP-ABI-001", SEC_APP, "ok", L.t("Yerel motor yüklendi", "Native engine loaded"), detail, "", data)
    }

    private fun checkMemory(): CheckResult {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalMb = mi.totalMem / (1024 * 1024)
        val availMb = mi.availMem / (1024 * 1024)
        val mode = prefs.getString("low_ram", "auto") ?: "auto"
        val nCtx = prefs.getInt("max_ctx", 2048)
        val kvQ8 = prefs.getBoolean("kv_q8", false)
        val entry = selectedModel()
        val data = linkedMapOf(
            "total_mb" to totalMb.toString(),
            "avail_mb" to availMb.toString(),
            "low_ram" to mode,
            "n_ctx" to nCtx.toString()
        )
        if (entry == null) {
            return CheckResult(
                "APP-MEM-001", SEC_APP, "ok", L.t("Bellek ölçüldü", "Memory measured"),
                L.t("Toplam $totalMb MB · boş $availMb MB · model seçili değil", "Total $totalMb MB · free $availMb MB · no model selected"), "", data
            )
        }
        val kvPerToken = if (kvQ8) 16L * 1024 else 30L * 1024
        val need = entry.sizeBytes + nCtx.toLong() * kvPerToken + 160L * 1024 * 1024
        val needMb = need / (1024 * 1024)
        val fits = need <= (mi.availMem * 0.85).toLong()
        data["need_mb"] = needMb.toString()
        data["fits"] = fits.toString()
        val detail = L.t("Toplam $totalMb MB · boş $availMb MB · model $needMb MB gerekir · mod: $mode", "Total $totalMb MB · free $availMb MB · model needs $needMb MB · mode: $mode")
        return when {
            fits -> CheckResult("APP-MEM-001", SEC_APP, "ok", "Bellek yeterli", detail, "", data)
            mode == "off" -> CheckResult(
                "APP-MEM-001", SEC_APP, "error", L.t("Bellek yetmiyor, katman akışı kapalı", "Not enough memory, layer streaming is off"),
                detail, L.t("Ayarlardan katman akışını 'auto' ya da 'on' yap.", "Set layer streaming to 'auto' or 'on' in Settings."), data
            )
            mode == "on" -> CheckResult(
                "APP-MEM-001", SEC_APP, "ok", L.t("Katman akışı açık", "Layer streaming is on"),
                L.t("$detail · ağırlıklar katman katman okunacak", "$detail · weights will be read layer by layer"), "", data
            )
            else -> CheckResult(
                "APP-MEM-001", SEC_APP, "warn", L.t("Katman akışı otomatik devreye girecek", "Layer streaming will start automatically"),
                detail, L.t("Daha hızlı yanıt için RAM boşaltabilirsin.", "Free up RAM for faster responses."), data
            )
        }
    }

    private fun checkBattery(): CheckResult {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        return if (ignoring) {
            CheckResult(
                "APP-BATT-001", SEC_APP, "ok", L.t("Pil optimizasyonu kapalı", "Battery optimization is off"),
                L.t("Android uzun indirme/eğitim izlemeyi durdurmayacak.", "Android will not stop long downloads/training monitoring.")
            )
        } else {
            CheckResult(
                "APP-BATT-001", SEC_APP, "warn", L.t("Pil optimizasyonu açık", "Battery optimization is on"),
                L.t("Android, uygulama arka plandayken indirmeyi/eğitim izlemeyi durdurabilir.", "Android may stop downloads/training monitoring while the app is in the background."),
                L.t("Sistem ayarlarından Kavra için 'Kısıtlanmamış' seç.", "Choose 'Unrestricted' for Kavra in system settings.")
            )
        }
    }

    private fun checkPermissions(): CheckResult {
        val allFiles = store.hasAllFilesAccess()
        val folder = store.folderUri
        if (folder == null) {
            return if (allFiles) {
                CheckResult(
                    "APP-PERM-001", SEC_APP, "ok", L.t("Otomatik tarama açık", "Automatic scanning is on"),
                    L.t("Tüm dosyalar erişimi verilmiş; GGUF dosyaları kendiliğinden bulunur.", "All-files access granted; GGUF files are found automatically.")
                )
            } else {
                CheckResult(
                    "APP-PERM-001", SEC_APP, "warn", L.t("Otomatik tarama kapalı", "Automatic scanning is off"),
                    L.t("Ne klasör izni ne de tüm dosyalar erişimi var.", "Neither folder permission nor all-files access is granted."),
                    L.t("Model düğmesinden klasör ekle ya da dosya aç.", "Add a folder or open a file from the model button.")
                )
            }
        }
        val readable = try {
            val docId = DocumentsContract.getTreeDocumentId(folder)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, docId)
            ctx.contentResolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null, null, null
            )?.use { it.moveToNext() }
            true
        } catch (t: Throwable) {
            false
        }
        return when {
            readable -> CheckResult(
                "APP-PERM-001", SEC_APP, "ok", L.t("Klasör erişimi geçerli", "Folder access is valid"),
                folder.toString()
            )
            allFiles -> CheckResult(
                "APP-PERM-001", SEC_APP, "warn", L.t("Klasör izni düştü", "Folder permission lost"),
                L.t("Tüm dosyalar erişimi olduğu için tarama yine çalışır.", "Scanning still works because all-files access is granted."),
                L.t("İstersen model düğmesinden klasörü yeniden seç.", "You can pick the folder again from the model button.")
            )
            else -> CheckResult(
                "APP-PERM-001", SEC_APP, "error", L.t("Klasör erişimi kayboldu", "Folder access lost"),
                L.t("Kaydedilmiş klasör izni artık okunamıyor.", "The saved folder permission can no longer be read."),
                L.t("Model düğmesinden klasörü yeniden seç.", "Pick the folder again from the model button.")
            )
        }
    }

    private fun checkStorage(): CheckResult {
        ensureModels()
        val stat = StatFs(ctx.filesDir.absolutePath)
        val avail = stat.availableBytes
        val availMb = avail / (1024 * 1024)
        val biggest = models.maxOfOrNull { it.sizeBytes } ?: 0L
        val need = biggest * 11 / 10 + 200L * 1024 * 1024
        val needMb = need / (1024 * 1024)
        val data = linkedMapOf(
            "avail_mb" to availMb.toString(),
            "need_mb" to needMb.toString()
        )
        return when {
            avail < 200L * 1024 * 1024 -> CheckResult(
                "APP-STORE-001", SEC_APP, "error", "Depolama neredeyse dolu",
                L.t("Boş alan: $availMb MB", "Free space: $availMb MB"), L.t("En az 200 MB boşalt.", "Free at least 200 MB."), data
            )
            avail < need -> CheckResult(
                "APP-STORE-001", SEC_APP, "warn", L.t("Depolama sınırlı", "Storage is limited"),
                L.t("Boş $availMb MB · model kopyası için ~$needMb MB gerekir", "Free $availMb MB · ~$needMb MB needed to copy the model"),
                L.t("Yer açmadan yeni model indirme.", "Do not download a new model without freeing space."), data
            )
            else -> CheckResult(
                "APP-STORE-001", SEC_APP, "ok", "Depolama yeterli",
                L.t("Boş $availMb MB · model için ~$needMb MB", "Free $availMb MB · ~$needMb MB for the model"), "", data
            )
        }
    }

    private fun checkCrash(): CheckResult {
        val crash = CrashStore.read(ctx)
        if (crash.isNullOrBlank()) {
            return CheckResult("APP-CRASH-001", SEC_APP, "ok", L.t("Çökme kaydı yok", "No crash log"))
        }
        val first = crash.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(4)
            .joinToString(" · ")
        return CheckResult(
            "APP-CRASH-001", SEC_APP, "warn", L.t("Son çökme kaydı var", "Last crash log exists"),
            first.take(300), L.t("Raporu paylaş; yığın izi incelenip düzeltilecek.", "Share the report; the stack trace will be inspected and fixed.")
        )
    }

    private fun checkBuild(): CheckResult {
        val pm = ctx.packageManager
        val info = pm.getPackageInfo(ctx.packageName, 0)
        val appInfo = ctx.applicationInfo
        val debuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val installed = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(info.firstInstallTime))
        val data = linkedMapOf(
            "version_name" to versionName,
            "version_code" to versionCode.toString(),
            "installed" to installed,
            "debuggable" to debuggable.toString()
        )
        val detail = "Kavra $versionName ($versionCode) · kurulum $installed"
        return if (debuggable) {
            CheckResult(
                "APP-BUILD-001", SEC_APP, "warn", L.t("Hata ayıklama derlemesi", "Debug build"),
                detail, L.t("Yayın için release APK kullan.", "Use a release APK for publishing."), data
            )
        } else {
            CheckResult("APP-BUILD-001", SEC_APP, "ok", L.t("Sürüm", "Version"), detail, "", data)
        }
    }

    private fun checkDevice(): CheckResult {
        val st = DeviceGuard.state(ctx)
        val data = linkedMapOf(
            "bound" to st.bound.toString(),
            "current_device" to st.currentLabel,
            "bound_device" to st.storedLabel,
            "fingerprint" to st.shortHash
        )
        return if (st.bound) {
            CheckResult(
                "APP-DEVICE-001", SEC_APP, "ok",
                L.t("Cihaz bağlı", "Device bound"),
                L.t(
                    "${st.currentLabel} · parmak izi ${st.shortHash}",
                    "${st.currentLabel} · fingerprint ${st.shortHash}"
                ),
                "",
                data
            )
        } else {
            CheckResult(
                "APP-DEVICE-001", SEC_APP, "error",
                L.t("Cihaz bağlı değil", "Device not bound"),
                L.t(
                    "Bu cihaz: ${st.currentLabel} · kayıtlı: ${st.storedLabel}",
                    "This device: ${st.currentLabel} · stored: ${st.storedLabel}"
                ),
                L.t(
                    "Uygulama verisi başka cihazdan taşınmış olabilir. " +
                        "Kaggle paneli kilitli; gerekirse uygulama verisini temizleyip yeniden bağla.",
                    "App data may have been copied from another device. " +
                        "The Kaggle panel is locked; clear app data to bind again if needed."
                ),
                data
            )
        }
    }

    // ---------------- models ----------------

    private fun checkModels(): CheckResult {
        ensureModels()
        if (models.isEmpty()) {
            return CheckResult(
                "MODEL-GGUF-001", SEC_MODEL, "warn", L.t("GGUF bulunamadı", "No GGUF found"),
                L.t("Cihazda geçerli boyutta .gguf dosyası yok.", "No .gguf file of a valid size on the device."),
                L.t("🎓 panelinden indir ya da dosyayı telefona at.", "Download it from the 🎓 panel or copy the file to the phone.")
            )
        }
        val invalid = models.filter { !it.valid }
        val data = linkedMapOf(
            "count" to models.size.toString(),
            "valid" to (models.size - invalid.size).toString(),
            "invalid" to invalid.size.toString()
        )
        if (invalid.isNotEmpty()) {
            return CheckResult(
                "MODEL-GGUF-001", SEC_MODEL, "error", L.t("Bozuk GGUF dosyası", "Broken GGUF file"),
                invalid.joinToString(", ") { it.name } .take(300),
                L.t("Dosyayı silip yeniden indir.", "Delete the file and download it again."), data
            )
        }
        val first = models.first()
        return CheckResult(
            "MODEL-GGUF-001", SEC_MODEL, "ok", L.t("${models.size} GGUF hazır", "${models.size} GGUFs ready"),
            "${first.name} · ${first.metaLine}", "", data
        )
    }

    private fun checkArchitecture(): CheckResult {
        val entry = selectedModel()
            ?: return CheckResult(
                "MODEL-ARCH-001", SEC_MODEL, "skip",
                L.t("Mimari denetimi", "Architecture check"),
                L.t("Model yok.", "No model.")
            )
        val problem = store.formatProblem(entry)
        val data = linkedMapOf(
            "name" to entry.name,
            "arch" to entry.arch,
            "layers" to entry.blockCount.toString(),
            "vocab" to entry.vocabSize.toString(),
            "slot" to store.activeSlot()
        )
        if (problem != null) {
            return CheckResult(
                "MODEL-ARCH-001", SEC_MODEL, "error",
                L.t("Model mimarisi uyumsuz", "Model architecture is incompatible"),
                problem,
                L.t(
                    "Kavra yalnızca llama + 16384 sözlük + 16–64 katman yükler. " +
                        "Fast slotu ayrıca 24 katman ister.",
                    "Kavra only loads llama + 16384 vocabulary + 16–64 layers. " +
                        "The Fast slot additionally requires 24 layers."
                ),
                data
            )
        }
        val slotIssue = store.slotProblem(entry)
        if (slotIssue != null) {
            return CheckResult(
                "MODEL-ARCH-001", SEC_MODEL, "warn",
                L.t("Slot beklentisi farklı", "Slot expectation differs"),
                slotIssue,
                L.t("Modeli uygun slota ata ya da başka model seç.", "Assign it to the right slot or pick another model."),
                data
            )
        }
        return CheckResult(
            "MODEL-ARCH-001", SEC_MODEL, "ok",
            L.t("Mimari uygun", "Architecture is compatible"),
            "${entry.arch} · ${entry.blockCount} katman · ${entry.vocabSize} vocab",
            "", data
        )
    }

    private fun checkSplits(): CheckResult {
        if (models.isEmpty()) {
            return CheckResult("MODEL-SPLIT-001", SEC_MODEL, "skip", L.t("Parçalı model", "Split model"), "Model yok.")
        }
        val names = models.map { it.name }.toSet()
        val regex = Regex("^(.*)-(\\d{5})-of-(\\d{5})\\.gguf$", RegexOption.IGNORE_CASE)
        val problems = ArrayList<String>()
        var splitModels = 0
        for (entry in models) {
            if (entry.splitCount <= 1) continue
            splitModels++
            val m = regex.find(entry.name) ?: continue
            val base = m.groupValues[1]
            val total = m.groupValues[3].toIntOrNull() ?: continue
            for (i in 1..total) {
                val part = String.format(Locale.US, "%s-%05d-of-%05d.gguf", base, i, total)
                if (part !in names) problems.add(part)
            }
        }
        if (splitModels == 0) {
            return CheckResult("MODEL-SPLIT-001", SEC_MODEL, "ok", L.t("Tek parça model", "Single-file model"), L.t("Çok parçalı model yok.", "No split model."))
        }
        return if (problems.isEmpty()) {
            CheckResult("MODEL-SPLIT-001", SEC_MODEL, "ok", L.t("Parçalar tam", "All parts present"), L.t("$splitModels parçalı model eksiksiz.", "$splitModels split models complete."))
        } else {
            CheckResult(
                "MODEL-SPLIT-001", SEC_MODEL, "error", L.t("Eksik model parçası", "Missing model part"),
                problems.take(6).joinToString(", "),
                L.t("Tüm parçaları aynı klasöre indir.", "Download all parts into the same folder.")
            )
        }
    }

    private fun checkSlots(): CheckResult {
        if (models.isEmpty()) {
            return CheckResult("MODEL-SLOT-001", SEC_MODEL, "skip", L.t("Model slotları", "Model slots"), "Model yok.")
        }
        val names = models.map { it.name }.toSet()
        val fast = store.slot("fast")
        val repus = store.slot("repus")
        val missing = ArrayList<String>()
        if (!fast.isNullOrEmpty() && fast !in names) missing.add("Fast → $fast")
        if (!repus.isNullOrEmpty() && repus !in names) missing.add("Repus → $repus")
        if (missing.isNotEmpty()) {
            return CheckResult(
                "MODEL-SLOT-001", SEC_MODEL, "error", "Slot bozuk",
                missing.joinToString(" · "), L.t("Modeli yeniden seç ve slotu ata.", "Select the model again and assign the slot.")
            )
        }
        if (fast.isNullOrEmpty() && repus.isNullOrEmpty()) {
            return CheckResult(
                "MODEL-SLOT-001", SEC_MODEL, "warn", L.t("Slot atanmamış", "No slot assigned"),
                L.t("Fast ve Repus slotları boş.", "Fast and Repus slots are empty."), L.t("Model ekranından slot ata.", "Assign a slot from the model screen.")
            )
        }
        return CheckResult(
            "MODEL-SLOT-001", SEC_MODEL, "ok", L.t("Slotlar tutarlı", "Slots are consistent"),
            "Fast: ${fast ?: "-"} · Repus: ${repus ?: "-"}"
        )
    }

    private fun checkModelHash(): CheckResult {
        val entry = selectedModel()
            ?: return CheckResult(
                "MODEL-HASH-001", SEC_MODEL, "skip",
                L.t("Model parmak izi", "Model fingerprint"),
                L.t("Model yok.", "No model.")
            )
        val file = entry.localFile
            ?: return CheckResult(
                "MODEL-HASH-001", SEC_MODEL, "skip",
                L.t("Model parmak izi", "Model fingerprint"),
                L.t("Model yerel kopya değil.", "Model is not a local copy.")
            )
        val expected = ModelIntegrity.expected(ctx, entry.name)
        if (expected == null) {
            val (_, hash) = ModelIntegrity.ensure(ctx, file)
            return CheckResult(
                "MODEL-HASH-001", SEC_MODEL, "ok",
                L.t("Parmak izi kaydedildi", "Fingerprint recorded"),
                L.t(
                    "${entry.name} · SHA-256 ${hash.take(16)}…",
                    "${entry.name} · SHA-256 ${hash.take(16)}…"
                ),
                "",
                linkedMapOf("sha256" to hash, "expected" to "first-run")
            )
        }
        val cached = ModelIntegrity.cached(ctx, file)
        val hash = if (cached != null) cached else ModelIntegrity.ensure(ctx, file).second
        val data = linkedMapOf(
            "sha256" to hash,
            "expected" to expected,
            "match" to (hash == expected).toString()
        )
        return if (hash == expected) {
            CheckResult(
                "MODEL-HASH-001", SEC_MODEL, "ok",
                L.t("Parmak izi eşleşiyor", "Fingerprint matches"),
                L.t(
                    "${entry.name} · SHA-256 ${hash.take(16)}…",
                    "${entry.name} · SHA-256 ${hash.take(16)}…"
                ),
                "",
                data
            )
        } else {
            CheckResult(
                "MODEL-HASH-001", SEC_MODEL, "error",
                L.t("Model parmak izi değişti", "Model fingerprint changed"),
                L.t(
                    "Beklenen ${expected.take(16)}… · şimdi ${hash.take(16)}…",
                    "Expected ${expected.take(16)}… · now ${hash.take(16)}…"
                ),
                L.t(
                    "Dosya değiştirilmiş olabilir. Modeli kaynağından yeniden indir; " +
                        "Kaggle indirmesi kilitli.",
                    "The file may have been replaced. Download the model again from its source; " +
                        "Kaggle download is locked."
                ),
                data
            )
        }
    }

    private fun checkContext(): CheckResult {
        val entry = selectedModel()
            ?: return CheckResult("MODEL-CTX-001", SEC_MODEL, "skip", L.t("Bağlam", "Context"), "Model yok.")
        val modelCtx = entry.contextLength.toIntOrNull()
            ?: return CheckResult(
                "MODEL-CTX-001", SEC_MODEL, "skip", L.t("Bağlam", "Context"),
                L.t("GGUF bağlam bilgisi yok.", "No GGUF context information.")
            )
        val nCtx = prefs.getInt("max_ctx", 2048)
        val data = linkedMapOf("model_ctx" to modelCtx.toString(), "app_ctx" to nCtx.toString())
        return if (nCtx > modelCtx) {
            CheckResult(
                "MODEL-CTX-001", SEC_MODEL, "warn", L.t("Bağlam modelden büyük", "Context is larger than the model"),
                L.t("Ayar $nCtx > model $modelCtx; fazlası kullanılamaz.", "Setting $nCtx > model $modelCtx; the excess cannot be used."),
                L.t("Ayarlardan bağlamı $modelCtx yap.", "Set the context to $modelCtx in Settings."), data
            )
        } else {
            CheckResult(
                "MODEL-CTX-001", SEC_MODEL, "ok", L.t("Bağlam uyumlu", "Context is compatible"),
                "Ayar $nCtx · model $modelCtx", "", data
            )
        }
    }

    private fun checkMmap(): CheckResult {
        val entry = selectedModel()
            ?: return CheckResult("MODEL-MMAP-001", SEC_MODEL, "skip", "mmap", "Model yok.")
        val file = entry.localFile
            ?: return CheckResult(
                "MODEL-MMAP-001", SEC_MODEL, "warn", L.t("Model yerel kopya değil", "Model is not a local copy"),
                L.t("Katman akışı için dosya uygulama deposunda olmalı.", "For layer streaming the file must be in app storage."),
                L.t("Model düğmesinden dosyayı içe aktar.", "Import the file from the model button.")
            )
        if (!file.exists()) {
            return CheckResult(
                "MODEL-MMAP-001", SEC_MODEL, "error", L.t("Model dosyası kayıp", "Model file is missing"),
                file.absolutePath
            )
        }
        return try {
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
                val len = minOf(ch.size(), 4096L)
                if (len > 0) {
                    val buf = ch.map(FileChannel.MapMode.READ_ONLY, 0, len)
                    buf.load()
                }
            }
            val inMaps = try {
                File("/proc/self/maps").bufferedReader().useLines { lines ->
                    lines.any { it.contains(file.absolutePath) }
                }
            } catch (_: Throwable) {
                null
            }
            if (inMaps == false) {
                CheckResult(
                    "MODEL-MMAP-001", SEC_MODEL, "warn", L.t("mmap çalıştı, harita okunamadı", "mmap worked, map could not be read"),
                    L.t("Dosya mmap edildi fakat /proc/self/maps içinde görünmedi.", "The file was mmap'ed but did not appear in /proc/self/maps."),
                    L.t("Katman akışı daha az etkili olabilir.", "Layer streaming may be less effective.")
                )
            } else {
                CheckResult(
                    "MODEL-MMAP-001", SEC_MODEL, "ok", L.t("mmap hazır", "mmap ready"),
                    L.t("${file.name} · ${file.length() / (1024 * 1024)} MB · katman akışı kullanılabilir", "${file.name} · ${file.length() / (1024 * 1024)} MB · layer streaming available")
                )
            }
        } catch (t: Throwable) {
            CheckResult(
                "MODEL-MMAP-001", SEC_MODEL, "error", L.t("mmap başarısız", "mmap failed"),
                t.javaClass.simpleName + ": " + (t.message ?: ""),
                "Dosya bozuk olabilir; yeniden indir."
            )
        }
    }

    private fun checkEngine(): CheckResult {
        val build = try {
            Llama.nativeBuildInfo()
        } catch (t: Throwable) {
            return CheckResult(
                "ENGINE-INFO-001", SEC_MODEL, "error", L.t("Motor bilgisi alınamadı", "Engine info unavailable"),
                t.javaClass.simpleName + ": " + (t.message ?: "")
            )
        }
        if (build.isBlank()) {
            return CheckResult("ENGINE-INFO-001", SEC_MODEL, "error", L.t("Motor bilgisi boş", "Engine info is empty"))
        }
        val loaded = if (loadedModelInfo.isBlank()) L.t("model yüklü değil", "no model loaded") else loadedModelInfo
        return CheckResult(
            "ENGINE-INFO-001", SEC_MODEL, "ok", L.t("Motor çalışıyor", "Engine is running"),
            build.lineSequence().firstOrNull()?.take(220) ?: build.take(220),
            loaded.take(160)
        )
    }

    // ---------------- network / kaggle ----------------

    private fun checkNetwork(includeNetwork: Boolean): CheckResult {
        if (!includeNetwork) {
            return CheckResult("NET-HTTP-001", SEC_NET, "skip", L.t("Ağ testi atlandı", "Network test skipped"), L.t("Kullanıcı ağ testini kapattı.", "The user disabled the network test."))
        }
        if (!hasNetwork()) {
            return CheckResult(
                "NET-HTTP-001", SEC_NET, "skip", L.t("Çevrimdışı", "Offline"),
                L.t("Ağ bağlantısı yok; ağ testleri atlandı.", "No network connection; network tests skipped.")
            )
        }
        val kaggle = probe("https://www.kaggle.com/")
        val github = probe("https://github.com/")
        val detail = "kaggle.com ${codeText(kaggle)} · github.com ${codeText(github)}"
        val data = linkedMapOf(
            "kaggle" to kaggle.toString(),
            "github" to github.toString()
        )
        return when {
            kaggle.first in 200..399 && github.first in 200..399 ->
                CheckResult("NET-HTTP-001", SEC_NET, "ok", L.t("Ağ erişimi var", "Network access available"), detail, "", data)
            kaggle.first == -1 || github.first == -1 ->
                CheckResult(
                    "NET-HTTP-001", SEC_NET, "warn", L.t("Ağ yanıt vermedi", "Network did not respond"),
                    detail, "Wi-Fi / mobil veriyi kontrol et.", data
                )
            else ->
                CheckResult(
                    "NET-HTTP-001", SEC_NET, "warn", L.t("Ağ yanıtı beklenmedik", "Unexpected network response"),
                    detail, L.t("Proxy / güvenlik duvarı engelliyor olabilir.", "A proxy / firewall may be blocking it."), data
                )
        }
    }

    private fun checkKaggleCreds(): CheckResult {
        val user = KaggleStore.username(ctx)
        val key = KaggleStore.apiKey(ctx)
        val slug = KaggleStore.kernelSlug(ctx)
        if (user.isBlank() || key.isBlank()) {
            return CheckResult(
                "KGL-CRED-001", SEC_NET, "warn", L.t("Kaggle bağlı değil", "Kaggle is not connected"),
                L.t("Kullanıcı adı veya API anahtarı yok.", "Username or API key is missing."),
                "🎓 panelinden Kaggle bilgilerini kaydet."
            )
        }
        val kind = when {
            key.startsWith("KGAT_") -> L.t("Bearer erişim belirteci", "Bearer access token")
            key.matches(Regex("[0-9a-fA-F]{32}")) -> L.t("eski API anahtarı", "legacy API key")
            else -> L.t("bilinmeyen biçim", "unknown format")
        }
        val data = linkedMapOf("user" to user, "slug" to slug, "key_kind" to kind)
        return if (kind == L.t("bilinmeyen biçim", "unknown format")) {
            CheckResult(
                "KGL-CRED-001", SEC_NET, "warn", L.t("Anahtar biçimi beklenmedik", "Unexpected key format"),
                L.t("Kullanıcı: $user · anahtar: $kind", "User: $user · key: $kind"), "Kaggle bilgilerini yeniden kaydet.", data
            )
        } else {
            CheckResult(
                "KGL-CRED-001", SEC_NET, "ok", L.t("Kaggle bilgileri kayıtlı", "Kaggle credentials saved"),
                L.t("Kullanıcı: $user · $kind · $slug", "User: $user · $kind · $slug"), "", data
            )
        }
    }

    private fun checkKaggleStatus(includeNetwork: Boolean): CheckResult {
        val user = KaggleStore.username(ctx)
        val key = KaggleStore.apiKey(ctx)
        val slug = KaggleStore.kernelSlug(ctx)
        if (user.isBlank() || key.isBlank()) {
            return CheckResult("KGL-STAT-001", SEC_NET, "skip", "Kaggle durumu", "Kimlik bilgisi yok.")
        }
        if (!includeNetwork) {
            return CheckResult("KGL-STAT-001", SEC_NET, "skip", "Kaggle durumu", L.t("Ağ testi kapalı.", "Network test is off."))
        }
        if (!hasNetwork()) {
            return CheckResult("KGL-STAT-001", SEC_NET, "skip", "Kaggle durumu", L.t("Çevrimdışı.", "Offline."))
        }
        val client = KaggleClient(user, key)
        val r = client.kernelStatus(slug)
        if (!r.ok) {
            return when (r.code) {
                401, 403 -> CheckResult(
                    "KGL-STAT-001", SEC_NET, "error", L.t("Kaggle kimlik doğrulaması başarısız", "Kaggle authentication failed"),
                    "HTTP ${r.code}", L.t("API anahtarını yenile ve yeniden kaydet.", "Refresh the API key and save it again.")
                )
                404 -> CheckResult(
                    "KGL-STAT-001", SEC_NET, "error", L.t("Notebook bulunamadı", "Notebook not found"),
                    slug, L.t("🎓 panelindeki notebook slug'ını kontrol et.", "Check the notebook slug in the 🎓 panel.")
                )
                -1 -> CheckResult(
                    "KGL-STAT-001", SEC_NET, "warn", L.t("Kaggle'a ulaşılamadı", "Could not reach Kaggle"),
                    r.body.take(200), L.t("Ağ bağlantısını kontrol et.", "Check the network connection.")
                )
                else -> CheckResult(
                    "KGL-STAT-001", SEC_NET, "warn", "Kaggle HTTP ${r.code}",
                    r.body.take(200)
                )
            }
        }
        val raw = Regex("\"status\"\\s*:\\s*\"([^\"]+)\"").find(r.body)
            ?.groupValues?.get(1) ?: ""
        val upper = raw.uppercase(Locale.US)
        val fail = Regex("\"failureMessage\"\\s*:\\s*\"([^\"]*)\"").find(r.body)
            ?.groupValues?.get(1) ?: ""
        return when {
            "ERROR" in upper || "FAILED" in upper -> CheckResult(
                "KGL-STAT-001", SEC_NET, "error", L.t("Kaggle koşusu hata verdi", "Kaggle run failed"),
                raw + if (fail.isNotBlank()) " · $fail" else "",
                L.t("Kaggle loglarını aç ve hatayı düzelt.", "Open the Kaggle logs and fix the error.")
            )
            "RUNNING" in upper -> CheckResult(
                "KGL-STAT-001", SEC_NET, "ok", L.t("Eğitim çalışıyor", "Training is running"),
                "Durum: $raw"
            )
            "COMPLETE" in upper -> {
                val (files, err) = client.listOutputs(slug)
                val gguf = files.filter { it.name.endsWith(".gguf", true) }
                if (err.isNotEmpty()) {
                    CheckResult(
                        "KGL-STAT-001", SEC_NET, "warn", L.t("Eğitim bitti, çıktı okunamadı", "Training finished, output could not be read"),
                        err.take(200)
                    )
                } else if (gguf.isEmpty()) {
                    CheckResult(
                        "KGL-STAT-001", SEC_NET, "error", L.t("Eğitim bitti ama GGUF yok", "Training finished but there is no GGUF"),
                        "Çıktı dosyası: ${files.joinToString(", ") { it.name }.take(200)}",
                        L.t("Notebook'un quantize adımını kontrol et.", "Check the notebook's quantize step.")
                    )
                } else {
                    CheckResult(
                        "KGL-STAT-001", SEC_NET, "ok", L.t("Eğitim bitti, GGUF hazır", "Training finished, GGUF is ready"),
                        gguf.joinToString(", ") { it.name + " (" + it.size / (1024 * 1024) + " MB)" }
                    )
                }
            }
            "QUEUED" in upper -> CheckResult(
                "KGL-STAT-001", SEC_NET, "ok", L.t("Eğitim sırada", "Training is queued"), "Durum: $raw"
            )
            raw.isBlank() -> CheckResult(
                "KGL-STAT-001", SEC_NET, "warn", L.t("Durum okunamadı", "Status could not be read"),
                r.body.take(200)
            )
            else -> CheckResult("KGL-STAT-001", SEC_NET, "ok", "Kaggle durumu", raw)
        }
    }

    private fun checkTrainingCache(): CheckResult {
        val whenMs = prefs.getLong("prog_time", 0L)
        if (whenMs == 0L) {
            return CheckResult(
                "TRN-CACHE-001", SEC_TRN, "skip", L.t("Eğitim ilerlemesi", "Training progress"),
                L.t("Kayıtlı ilerleme yok.", "No saved progress.")
            )
        }
        val ageMin = (System.currentTimeMillis() - whenMs) / 60000
        val tokens = prefs.getLong("prog_tokens", 0L)
        val loss = prefs.getLong("prog_loss_milli", 0L) / 1000.0
        val step = prefs.getInt("prog_step", 0)
        val total = prefs.getInt("prog_total", 0)
        val tps = prefs.getInt("prog_tps", 0)
        val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date(whenMs))
        val detail = L.t("Son veri $stamp ($ageMin dk önce) · adım $step/$total · ", "Last data $stamp ($ageMin min ago) · step $step/$total · ") +
            "${tokens / 1_000_000.0}M token · loss ${String.format(Locale.US, "%.3f", loss)} · $tps tok/s"
        return when {
            ageMin <= 15 -> CheckResult("TRN-CACHE-001", SEC_TRN, "ok", L.t("İlerleme taze", "Progress is fresh"), detail)
            ageMin <= 120 -> CheckResult(
                "TRN-CACHE-001", SEC_TRN, "warn", L.t("İlerleme eski", "Progress is old"),
                detail, L.t("🎓 panelini açıp canlı durumu yenile.", "Open the 🎓 panel and refresh the live status.")
            )
            else -> CheckResult(
                "TRN-CACHE-001", SEC_TRN, "warn", L.t("İlerleme çok eski", "Progress is very old"),
                detail, L.t("Eğitim durmuş olabilir; Kaggle durumunu kontrol et.", "Training may have stopped; check the Kaggle status.")
            )
        }
    }

    // ---------------- helpers ----------------

    private fun guard(
        code: String,
        section: String,
        title: String,
        block: () -> CheckResult
    ): CheckResult = try {
        block()
    } catch (t: Throwable) {
        CheckResult(
            code, section, "error", L.t("$title kontrolü çöktü", "$title check crashed"),
            t.javaClass.simpleName + ": " + (t.message ?: ""),
            L.t("Raporu paylaş; hata kodu incelenecek.", "Share the report; the error code will be inspected.")
        )
    }

    private fun selectedModel(): ModelEntry? {
        val fast = store.slot("fast")
        val repus = store.slot("repus")
        val active = store.activeSlot()
        val wanted = if (active == "repus") repus ?: fast else fast ?: repus
        ensureModels()
        val pool = models
        if (pool.isEmpty()) return null
        return pool.firstOrNull { it.name == wanted && it.valid }
            ?: pool.firstOrNull { it.valid }
            ?: pool.first()
    }

    private fun hasNetwork(): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Throwable) {
        false
    }

    private fun probe(url: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Kavra-Troubleshoot/1.0")
            conn.responseCode to ""
        } catch (t: Throwable) {
            -1 to (t.message ?: t.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    private fun codeText(r: Pair<Int, String>): String =
        if (r.first < 0) L.t("erişilemedi", "unreachable") else "HTTP ${r.first}"

    companion object {
        const val SEC_APP = "Cihaz & uygulama"
        const val SEC_MODEL = "Model & motor"
        const val SEC_NET = "Ağ & Kaggle"
        const val SEC_TRN = "Eğitim"
    }
}

/** Writes the report next to the models: /sdcard/Download/Kavra/. */
object TroubleshootFiles {

    data class Saved(val txt: File?, val json: File?, val note: String)

    fun save(ctx: Context, report: TroubleshootReport): Saved {
        val text = renderText(ctx, report)
        val json = renderJson(ctx, report)
        val candidates = ArrayList<File>()
        try {
            val downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
            candidates.add(File(downloads, "Kavra"))
        } catch (_: Throwable) {
        }
        ctx.getExternalFilesDir(null)?.let { candidates.add(File(it, "Kavra")) }
        candidates.add(File(ctx.filesDir, "reports"))

        var lastError = ""
        for (dir in candidates) {
            try {
                if (!dir.exists() && !dir.mkdirs()) continue
                val txt = File(dir, "troubleshoot-latest.txt")
                val jsonFile = File(dir, "troubleshoot-latest.json")
                txt.writeText(text)
                jsonFile.writeText(json)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(Date(report.startedAt))
                File(dir, "troubleshoot-$stamp.txt").writeText(text)
                File(dir, "troubleshoot-$stamp.json").writeText(json)
                prune(dir)
                return Saved(txt, jsonFile, "Rapor kaydedildi: ${txt.absolutePath}")
            } catch (t: Throwable) {
                lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
            }
        }
        return Saved(null, null, L.t("Rapor yazılamadı: $lastError", "Could not write report: $lastError"))
    }

    private fun prune(dir: File) {
        try {
            val files = dir.listFiles { f ->
                f.isFile && f.name.matches(Regex("troubleshoot-\\d{8}-\\d{6}\\.(txt|json)"))
            } ?: return
            val stamps = files.map { it.name.substringAfter("troubleshoot-").substringBefore('.') }
                .distinct()
                .sortedDescending()
            stamps.drop(5).forEach { old ->
                files.filter { it.name.contains(old) }.forEach { it.delete() }
            }
        } catch (_: Throwable) {
        }
    }

    fun renderText(ctx: Context, report: TroubleshootReport): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date(report.startedAt))
        val sb = StringBuilder()
        sb.append("Kavra Sorun Giderme Raporu\n")
        sb.append("Uygulama: ").append(appVersion(ctx)).append('\n')
        sb.append("Cihaz: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Tarih: ").append(stamp).append('\n')
        sb.append(L.t("Süre: ", "Duration: ")).append(report.durationMs).append(" ms\n")
        sb.append(L.t("Sonuç: ", "Result: ")).append(report.summary.uppercase(Locale.US))
            .append(" (ok ").append(report.oks)
            .append(L.t(", uyarı ", ", warnings ")).append(report.warns)
            .append(", hata ").append(report.errors)
            .append(L.t(", atlandı ", ", skipped ")).append(report.skips).append(")\n")
        report.deepTest?.let {
            sb.append("Derin motor testi: ").append(it).append('\n')
        }
        sb.append('\n')
        val sections = report.checks.groupBy { it.section }
        for ((section, checks) in sections) {
            sb.append("== ").append(section).append(" ==\n")
            for (c in checks) {
                sb.append('[').append(statusLabel(c.status)).append("] ")
                    .append(c.code).append(" — ").append(c.title).append('\n')
                if (c.detail.isNotBlank()) sb.append("  ").append(c.detail).append('\n')
                if (c.hint.isNotBlank()) sb.append(L.t("  öneri: ", "  hint: ")).append(c.hint).append('\n')
            }
            sb.append('\n')
        }
        sb.append(L.t("Not: paylaşmadan önce anahtarlar, e-postalar ve genel IP'ler gizlenir.\n", "Note: keys, emails and public IPs are redacted before sharing.\\n"))
        return Redact.apply(sb.toString(), ctx)
    }

    fun renderJson(ctx: Context, report: TroubleshootReport): String {
        val root = JSONObject()
        root.put("app", JSONObject().apply {
            put("package", ctx.packageName)
            put("version_name", appVersion(ctx))
            put("version_code", appVersionCode(ctx))
        })
        root.put("device", JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("android", Build.VERSION.RELEASE)
            put("sdk", Build.VERSION.SDK_INT)
            put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
        })
        root.put("checked_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
            .format(Date(report.startedAt)))
        root.put("duration_ms", report.durationMs)
        root.put("result", report.result)
        root.put("counts", JSONObject().apply {
            put("ok", report.oks)
            put("warn", report.warns)
            put("error", report.errors)
            put("skip", report.skips)
        })
        val arr = JSONArray()
        for (c in report.checks) {
            arr.put(JSONObject().apply {
                put("code", c.code)
                put("section", c.section)
                put("status", c.status)
                put("title", c.title)
                put("detail", c.detail)
                put("hint", c.hint)
                put("data", JSONObject().apply {
                    c.data.forEach { (k, v) -> put(k, v) }
                })
            })
        }
        root.put("checks", arr)
        report.deepTest?.let { root.put("deep_test", it) }
        return Redact.apply(root.toString(2), ctx)
    }

    private fun appVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun appVersionCode(ctx: Context): Long = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (_: Throwable) {
        0L
    }

    private fun statusLabel(status: String): String = when (status) {
        "ok" -> "OK"
        "warn" -> "UYARI"
        "error" -> "HATA"
        else -> "ATLANDI"
    }
}

/** Removes secrets before a report leaves the device. */
object Redact {

    private val kgat = Regex("KGAT_[A-Za-z0-9_\\-]+")
    private val hex32 = Regex("\\b[0-9a-fA-F]{32}\\b")
    private val email = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val auth = Regex("(?i)(authorization|api[_-]?key|token)\\s*[:=]\\s*\\S+")
    private val ipv4 = Regex("\\b(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b")

    fun apply(raw: String, ctx: Context): String {
        var s = raw
        s = s.replace(kgat, "KGAT_***")
        s = s.replace(hex32, "***")
        s = s.replace(email, "***@***")
        s = s.replace(auth) { m ->
            val key = m.groupValues[1]
            "$key: ***"
        }
        s = ipv4.replace(s) { m ->
            val a = m.groupValues[1].toIntOrNull() ?: 0
            val b = m.groupValues[2].toIntOrNull() ?: 0
            val priv = a == 10 || a == 127 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
            if (priv) m.value else "***.***.***.***"
        }
        try {
            val home = ctx.filesDir.absolutePath
            if (home.isNotEmpty()) s = s.replace(home, "~")
        } catch (_: Throwable) {
        }
        return s
    }
}
