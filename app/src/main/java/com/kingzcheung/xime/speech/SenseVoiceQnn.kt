package com.kingzcheung.xime.speech

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.kingzcheung.xime.model.ModelStorage
import com.kingzcheung.xime.util.FileLogger
import java.io.Closeable
import java.io.File

/**
 * Qualcomm Hexagon HTP NPU SenseVoice 加速后端（仅运行于独立 `:asr` 进程）：
 * - 默认频率（`htp_perf_mode = false`）实测每句净耗电仅 138 mJ（CPU INT8 1,176 mJ 的 1/8.5）、CPU 时间约 1/10；
 * - 首次对当前芯片/运行时/模型签名建图前先落盘哨兵文件 `qnn_probe.lock`，并试跑 1 秒静音校验输出维度与有限值；
 *   若底层驱动崩溃导致 `:asr` 重启，下次检测到残留锁文件即自动拉黑当前签名并永久回退 CPU，绝不牵连输入法主进程；
 * - 直接产出逐帧 Top-20 对数概率与语种/事件标记，100% 兼容 [SenseVoiceCtc] 的用户词加分（[CtcHotwordSearch]）与两遍融合（[EvidenceFusion]）。
 */
internal object SenseVoiceQnn {
    private const val TAG = "SenseVoiceQnn"
    private const val RUNTIME_MODEL_ID = "qnn-htp-runtime"
    private const val SENSEVOICE_QNN_MODEL_ID = "sense-voice-qnn"
    private const val PROBE_LOCK_FILE = "qnn_probe.lock"
    private const val BLACKLIST_FILE = "qnn_blacklist.stamp"
    private const val VERIFIED_FILE = "qnn_verified.stamp"
    /** 通用 `libmodel.so` 在机上首次生成 `context.bin` 峰值内存约 1.7 GB，低内存设备仅允许加载预编译 `model.bin`。 */
    private const val MIN_COMPILE_MEMORY = 6L * 1024 * 1024 * 1024

    /** sherpa-onnx QNN HTP 支持并验证过的高通骁龙 8 系 / 7+ 系芯片前缀（SM8350 / Hexagon V68 及更新）。 */
    private val SUPPORTED_SOC_PREFIXES = listOf(
        "SM8350", "SM8450", "SM8475", "SM8550", "SM8635", "SM8650", "SM8750",
        "SM7475", "SM7675", "QCS8550",
    )

    @Volatile private var jniChecked = false
    @Volatile private var jniAvailable = false

    private fun ensureJniLoaded(): Boolean {
        if (jniChecked) return jniAvailable
        synchronized(this) {
            if (jniChecked) return jniAvailable
            jniAvailable = try {
                System.loadLibrary("cyime_qnn")
                nativeIsCompiled()
            } catch (_: Throwable) {
                false
            }
            jniChecked = true
            return jniAvailable
        }
    }

    internal fun socModel(): String {
        val raw = runCatching {
            if (com.kingzcheung.xime.platform.AndroidPlatform.socInfo) Build.SOC_MODEL.orEmpty() else ""
        }.getOrDefault("").trim().uppercase()
        if (raw.isNotEmpty() && raw != "UNKNOWN") return raw
        return runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java, String::class.java)
            (get.invoke(null, "ro.soc.model", "") as? String).orEmpty().trim().uppercase()
        }.getOrDefault("")
    }

    internal fun isSupportedSoc(soc: String = socModel()): Boolean =
        soc.isNotEmpty() && SUPPORTED_SOC_PREFIXES.any { soc.startsWith(it) }

    private fun hasCdspRpcDriver(): Boolean =
        File("/vendor/lib64/libcdsprpc.so").isFile || File("/system/vendor/lib64/libcdsprpc.so").isFile

    private data class ResolvedFiles(
        val soc: String,
        val runtimeDir: File,
        val modelSo: File?,
        val contextBin: File,
        val precompiled: Boolean,
        val stamp: String,
    )

    private fun candidateRuntimeDirs(context: Context): List<File> = buildList {
        add(ModelStorage.getModelDir(context, RUNTIME_MODEL_ID))
        add(File(context.filesDir, "models/qnn-runtime"))
        add(File(context.noBackupFilesDir, "qnn-runtime"))
        context.getExternalFilesDir(null)?.let { add(File(it, "qnn-runtime")) }
    }

    private fun candidateModelDirs(context: Context, senseVoiceDir: File?): List<File> = buildList {
        if (senseVoiceDir != null) {
            add(File(senseVoiceDir, "qnn"))
            add(senseVoiceDir)
        }
        add(ModelStorage.getModelDir(context, SENSEVOICE_QNN_MODEL_ID))
        add(File(context.filesDir, "models/sense-voice-qnn"))
        add(File(context.noBackupFilesDir, "sense-voice-qnn"))
        context.getExternalFilesDir(null)?.let { add(File(it, "sense-voice-qnn")) }
    }

    /**
     * `/sdcard/Android/data/...`（externalFilesDir）挂载带 `noexec`，`dlopen` 会被内核拦截；
     * 若运行库或 `libmodel.so` 位于外部存储，先按大小+修改时间增量同步到内部 `noBackupFilesDir` 并设为只读（Android 14+ W^X）。
     */
    private fun ensureInternalExecutableDir(context: Context, sourceDir: File): File {
        val internalPrefix = context.filesDir.parentFile?.absolutePath ?: "/data/"
        if (sourceDir.absolutePath.startsWith(internalPrefix)) {
            sourceDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".so")) runCatching { f.setReadOnly() }
            }
            return sourceDir
        }
        val stagedDir = File(context.noBackupFilesDir, "qnn-runtime-exec").apply { mkdirs() }
        sourceDir.listFiles()?.forEach { src ->
            if (!src.isFile) return@forEach
            val dst = File(stagedDir, src.name)
            if (!dst.isFile || dst.length() != src.length()) {
                runCatching { dst.setWritable(true, true); dst.delete() }
                src.inputStream().use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
            }
            if (dst.name.endsWith(".so")) runCatching { dst.setReadOnly() }
        }
        return stagedDir
    }

    private fun ensureInternalModelSo(context: Context, modelSo: File?): File? {
        if (modelSo == null) return null
        val internalPrefix = context.filesDir.parentFile?.absolutePath ?: "/data/"
        if (modelSo.absolutePath.startsWith(internalPrefix)) {
            runCatching { modelSo.setReadOnly() }
            return modelSo
        }
        val cacheDir = File(context.noBackupFilesDir, "qnn-cache").apply { mkdirs() }
        val dst = File(cacheDir, modelSo.name)
        if (!dst.isFile || dst.length() != modelSo.length()) {
            runCatching { dst.setWritable(true, true); dst.delete() }
            modelSo.inputStream().use { inp -> dst.outputStream().use { out -> inp.copyTo(out) } }
        }
        runCatching { dst.setReadOnly() }
        return dst
    }

    private fun resolve(context: Context, senseVoiceDir: File?): ResolvedFiles? {
        if (!Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) return null
        val soc = socModel()
        if (!isSupportedSoc(soc) || !hasCdspRpcDriver()) return null

        val rawRuntimeDir = candidateRuntimeDirs(context).firstOrNull { dir ->
            File(dir, "libQnnHtp.so").isFile && File(dir, "libQnnSystem.so").isFile
        } ?: return null
        val runtimeDir = runCatching { ensureInternalExecutableDir(context, rawRuntimeDir) }.getOrNull() ?: return null

        val cacheDir = File(context.noBackupFilesDir, "qnn-cache").apply { mkdirs() }
        for (dir in candidateModelDirs(context, senseVoiceDir)) {
            if (!dir.isDirectory) continue
            val socBin = File(dir, "context.$soc.bin").takeIf { it.isFile && it.length() > 0L }
                ?: File(dir, "model.$soc.bin").takeIf { it.isFile && it.length() > 0L }
                ?: File(dir, "model.bin").takeIf { it.isFile && it.length() > 0L }
            val cachedBin = File(cacheDir, "sensevoice-$soc.bin")
            val rawModelSo = File(dir, "libmodel.so").takeIf { it.isFile && it.length() > 0L }

            if (socBin != null) {
                val stamp = "$soc|rt:${File(runtimeDir, "libQnnHtp.so").length()}|bin:${socBin.absolutePath}:${socBin.length()}:${socBin.lastModified()}"
                return ResolvedFiles(soc, runtimeDir, null, socBin, precompiled = true, stamp = stamp)
            }
            if (rawModelSo != null) {
                val pre = cachedBin.isFile && cachedBin.length() > 0L
                val stagedSo = if (pre) null else runCatching { ensureInternalModelSo(context, rawModelSo) }.getOrNull()
                val stamp = "$soc|rt:${File(runtimeDir, "libQnnHtp.so").length()}|so:${rawModelSo.absolutePath}:${rawModelSo.length()}:${rawModelSo.lastModified()}"
                return ResolvedFiles(soc, runtimeDir, stagedSo, cachedBin, precompiled = pre, stamp = stamp)
            }
        }
        return null
    }

    /** 快速判断当前设备是否具备可用的高通 NPU 运行库与 SenseVoice QNN 模型（且未被哨兵拉黑）。 */
    fun isCandidate(context: Context, senseVoiceDir: File?): Boolean {
        val resolved = resolve(context, senseVoiceDir) ?: return false
        val blacklist = File(context.noBackupFilesDir, BLACKLIST_FILE)
        if (blacklist.isFile && runCatching { blacklist.readText().trim() }.getOrNull() == resolved.stamp) {
            return false
        }
        if (!resolved.precompiled && !canCompileOnDevice(context)) return false
        return ensureJniLoaded()
    }

    private fun canCompileOnDevice(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        if (am.isLowRamDevice) return false
        val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        return info.totalMem >= MIN_COMPILE_MEMORY
    }

    fun tryOpen(context: Context, senseVoiceDir: File?): Session? {
        val resolved = resolve(context, senseVoiceDir) ?: return null
        if (!ensureJniLoaded()) return null

        val noBackup = context.noBackupFilesDir
        val lockFile = File(noBackup, PROBE_LOCK_FILE)
        val blacklistFile = File(noBackup, BLACKLIST_FILE)
        val verifiedFile = File(noBackup, VERIFIED_FILE)

        if (blacklistFile.isFile && runCatching { blacklistFile.readText().trim() }.getOrNull() == resolved.stamp) {
            FileLogger.w(TAG, "QNN blacklisted for ${resolved.soc}, using CPU")
            return null
        }
        if (lockFile.isFile && runCatching { lockFile.readText().trim() }.getOrNull() == resolved.stamp) {
            // 上一次加载或试跑期间进程非正常退出：记录黑名单，后续永久走 CPU。
            runCatching { blacklistFile.writeText(resolved.stamp) }
            runCatching { lockFile.delete() }
            FileLogger.w(TAG, "Previous QNN probe crashed on ${resolved.soc}; blacklisted and falling back to CPU")
            return null
        }
        if (!resolved.precompiled && !canCompileOnDevice(context)) {
            FileLogger.w(TAG, "Device RAM < 6 GB; skipping on-device QNN libmodel.so compilation")
            return null
        }

        val alreadyVerified = verifiedFile.isFile &&
            runCatching { verifiedFile.readText().trim() }.getOrNull() == resolved.stamp

        if (!alreadyVerified) {
            runCatching {
                noBackup.mkdirs()
                lockFile.writeText(resolved.stamp)
            }
        }

        val startedAt = System.nanoTime()
        val handle = try {
            nativeCreate(
                resolved.runtimeDir.absolutePath,
                resolved.modelSo?.absolutePath.orEmpty(),
                resolved.contextBin.absolutePath,
                !resolved.precompiled,
            )
        } catch (t: Throwable) {
            FileLogger.w(TAG, "QNN nativeCreate threw: ${t.message}")
            0L
        }
        if (handle == 0L) {
            if (!alreadyVerified) {
                runCatching { blacklistFile.writeText(resolved.stamp) }
                runCatching { lockFile.delete() }
            }
            return null
        }

        val expectedFrames = nativeExpectedFrames(handle)
        if (expectedFrames <= 0) {
            nativeDestroy(handle)
            runCatching { blacklistFile.writeText(resolved.stamp) }
            runCatching { lockFile.delete() }
            return null
        }

        val session = Session(handle, expectedFrames, resolved.soc)
        if (!alreadyVerified) {
            // 首次启用必试跑 1 秒静音（98 帧 80 维 0 特征），校验 NPU 端到端链路可靠后再解除哨兵锁。
            val probeOk = session.probeSilence()
            runCatching { lockFile.delete() }
            if (!probeOk) {
                session.close()
                runCatching { blacklistFile.writeText(resolved.stamp) }
                FileLogger.w(TAG, "QNN silence probe failed on ${resolved.soc}; blacklisted and falling back to CPU")
                return null
            }
            runCatching { verifiedFile.writeText(resolved.stamp) }
        }

        FileLogger.i(
            TAG,
            "SenseVoice QNN HTP active on ${resolved.soc} (expectedFrames=$expectedFrames, " +
                "precompiled=${resolved.precompiled}, initMs=${(System.nanoTime() - startedAt) / 1_000_000})",
        )
        return session
    }

    internal class Output(
        val frames: List<CtcHotwordSearch.Frame>,
        val langId: Int,
        val eventId: Int,
    )

    internal class Session(
        private var handle: Long,
        val expectedFrames: Int,
        val soc: String,
    ) : Closeable {

        @Synchronized
        fun probeSilence(): Boolean {
            val probeFbank = FloatArray(98 * 80)
            val out = runFbankSlice(probeFbank, 98, languageId = 3, textNormId = 14) ?: return false
            return out.frames.isNotEmpty() && out.frames.all { f ->
                f.blank.isFinite() && f.ids[0] >= 0 && f.logp[0].isFinite()
            }
        }

        @Synchronized
        fun runFbankSlice(
            rawFbank80: FloatArray,
            numFbankFrames: Int,
            languageId: Int,
            textNormId: Int,
        ): Output? {
            val h = handle
            if (h == 0L || numFbankFrames <= 0) return null
            val topK = SenseVoiceCtc.TOP_K
            val tagEvent = IntArray(2)
            val topIds = IntArray(expectedFrames * topK)
            val topLps = FloatArray(expectedFrames * topK)
            val blankLps = FloatArray(expectedFrames)
            val valid = nativeRunTopK(
                h, rawFbank80, numFbankFrames, languageId, textNormId,
                topK, tagEvent, topIds, topLps, blankLps,
            )
            if (valid <= 0) return null
            val frames = ArrayList<CtcHotwordSearch.Frame>(valid)
            for (t in 0 until valid) {
                val base = t * topK
                frames.add(
                    CtcHotwordSearch.Frame(
                        topIds.copyOfRange(base, base + topK),
                        topLps.copyOfRange(base, base + topK),
                        blankLps[t],
                    ),
                )
            }
            return Output(frames, tagEvent[0], tagEvent[1])
        }

        @Synchronized
        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeDestroy(h)
            }
        }
    }

    @JvmStatic private external fun nativeIsCompiled(): Boolean
    @JvmStatic private external fun nativeCreate(
        runtimeDir: String,
        modelSoPath: String,
        contextBinPath: String,
        saveContextBin: Boolean,
    ): Long
    @JvmStatic private external fun nativeExpectedFrames(handle: Long): Int
    @JvmStatic private external fun nativeRunTopK(
        handle: Long,
        rawFbank80: FloatArray,
        numFbankFrames: Int,
        languageId: Int,
        textNormId: Int,
        topK: Int,
        outTagAndEvent: IntArray,
        outTopIds: IntArray,
        outTopLogProbs: FloatArray,
        outBlankLogProbs: FloatArray,
    ): Int
    @JvmStatic private external fun nativeDestroy(handle: Long)
}
