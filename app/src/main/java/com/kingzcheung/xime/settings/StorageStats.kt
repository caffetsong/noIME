package com.kingzcheung.xime.settings

import android.content.Context
import android.os.Environment
import com.kingzcheung.xime.clipboard.ClipboardImages
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.feedback.Feedbacks
import com.kingzcheung.xime.model.ModelManager
import com.kingzcheung.xime.rime.RimePaths
import com.kingzcheung.xime.settings.SchemaManifestManager.BUILTIN_PACKAGE_ID
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * 存储空间分类统计与清除（设置 → 关于 → 存储空间）。
 *
 * 各类目按顺序统计，同一文件的硬链接（如九键词组模型同时在 models/ 和 rime/）只计入先出现的类目，
 * 总数与系统设置里的应用数据一致；外部私有目录（语音调优录音、个人手写模型、训练样本、导出快照等）
 * 拆分为具名类目并全部支持手动清理。
 */
object StorageStats {

    const val ID_CACHE = "cache"
    const val ID_LOGS = "logs"
    const val ID_SCHEMA_CACHE = "schema_cache"
    const val ID_CLIPBOARD = "clipboard"
    const val ID_MODELS = "models"
    const val ID_PLUGINS = "plugins"
    const val ID_SCHEMAS = "schemas"
    const val ID_MARKET_PACKAGES = "market_packages"
    const val ID_OCR_MODELS = "ocr_models"
    const val ID_SPEAKER = "speaker"
    const val ID_SPEECH_TUNING = "speech_tuning"
    const val ID_PERSONAL_HANDWRITING = "personal_handwriting"
    const val ID_HANDWRITING_SAMPLES = "handwriting_samples"
    const val ID_SAVED_CAPTIONS = "saved_captions"
    const val ID_TRANSCRIPTIONS = "transcriptions"
    const val ID_DEV_EXPORTS = "dev_exports"
    const val ID_OTHER = "other"

    private val OPTIONAL_CATEGORIES = setOf(
        ID_MARKET_PACKAGES,
        ID_SPEAKER,
        ID_SPEECH_TUNING,
        ID_PERSONAL_HANDWRITING,
        ID_HANDWRITING_SAMPLES,
        ID_SAVED_CAPTIONS,
        ID_TRANSCRIPTIONS,
        ID_DEV_EXPORTS,
    )

    private const val CAPTION_FEED_FILE = "caption-feed.wav"

    /**
     * 「导出快照与临时数据」只删这里写明的东西（外部私有目录 Android/data/<包名>/files/ 下）：开发用的词库快照、
     * 触控统计（cyime-dev/），adb 推进来学/忘的词表（learn.tsv / unlearn.tsv）。
     * 以前反过来写「除了几个专类目录，别的全删」：本机实测代价表 perf-costs.json、以后新加的目录也会被递归删掉（12-13 P0 排查 R03）。
     * 没写在这里的一律不删；新加一种可清的临时文件，在这里加一行并在 StorageStatsTest 里加一条。
     */
    internal val DEV_EXPORT_ENTRIES = setOf("cyime-dev", "learn.tsv", "unlearn.tsv")

    /** 统计类目（只读信息；清除能力见 [clearCategory]）。 */
    data class Category(
        val id: String,
        val title: String,
        val description: String,
        val sizeBytes: Long,
        /** 提供就地"清理"按钮 */
        val clearable: Boolean,
        /** 点击行跳转对应管理页（如插件） */
        val navigable: Boolean = false,
    )

    // ── 路径 ──

    fun modelsDir(context: Context): File = File(context.filesDir, "models")
    fun rimeDir(context: Context): File = File(context.filesDir, "rime")
    /** 占空间的编译结果：正在用的和正在编的；现在是同一个文件夹。 */
    private fun rimeBuildDirs(context: Context): List<File> =
        listOf(RimePaths.activeBuild(context), RimePaths.candidateBuild(context)).distinct()
    fun rimeLogsDir(context: Context): File = File(context.filesDir, "rime/logs")
    fun pluginsDir(context: Context): File = File(context.filesDir, "plugins")
    fun pluginIconsDir(context: Context): File = File(context.filesDir, "plugin_icons")
    fun logsDir(context: Context): File = File(context.filesDir, "logs")
    fun feedbackRecordingsDir(context: Context): File = File(context.filesDir, "feedback/recordings")
    /** 旧版本的语音模型目录；新版首次使用时迁到 models/，没迁走的残留也算模型。 */
    fun legacyAsrModelsDir(context: Context): File = File(context.filesDir, "asr_models")
    fun speakerDir(context: Context): File = File(context.filesDir, "speaker")
    fun transcriptionsDir(context: Context): File = File(context.filesDir, "transcriptions")

    /** 方案市场下载包目录（与 rime/ 同级；builtin 子目录为内置方案包，不可清除）。 */
    fun marketDir(context: Context): File = File(context.filesDir, "market")
    fun speechTuningDirs(context: Context): List<File> = listOfNotNull(
        context.getExternalFilesDir(null)?.let { File(it, "speech_tuning") },
        context.getExternalFilesDir(null)?.let { File(it, CAPTION_FEED_FILE) },
        File(context.filesDir, "speech_tuning"),
    )
    fun personalHandwritingDirs(context: Context): List<File> = listOfNotNull(
        context.getExternalFilesDir(null)?.let { File(it, "handwriting_models") },
        File(context.filesDir, "handwriting_models"),
    )
    fun handwritingSampleDirs(context: Context): List<File> = listOfNotNull(
        File(context.filesDir, "handwriting_training"),
        context.getExternalFilesDir(null)?.let { File(it, "handwriting_training") },
    )
    fun savedCaptionsDir(context: Context): File? =
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

    fun clipboardDbFiles(context: Context): List<File> {
        val dbDir = File(context.filesDir, "databases")
        return listOf("clipboard.db", "clipboard.db-wal", "clipboard.db-shm")
            .map { File(dbDir, it) }
            .filter { it.exists() }
    }

    // ── 统计 ──

    /** 递归统计目录大小；目录不存在返回 0。 */
    fun directorySize(dir: File?): Long = SizeCounter().count(dir)

    /** 跨多次统计记住已经算过的文件和目录：硬链接和重叠目录只计一次，不跟随符号链接。 */
    class SizeCounter {
        private val seen = HashSet<Any>()

        fun count(file: File?): Long {
            if (file == null) return 0
            val attributes = runCatching {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull() ?: return 0
            if (attributes.isSymbolicLink) return 0
            // Unix 上 fileKey 是设备号 + inode，硬链接相同；拿不到时退回路径。
            if (!seen.add(attributes.fileKey() ?: file.absoluteFile.normalize().path)) return 0
            if (attributes.isDirectory) return file.listFiles()?.sumOf { count(it) } ?: 0L
            return attributes.size()
        }
    }

    /** 汇总各类目占用（IO 耗时，须在后台线程调用）。 */
    fun collectCategories(context: Context): List<Category> {
        val counter = SizeCounter()
        // 顺序决定硬链接归属：模型在前，rime/ 里指向同一份模型的链接不再计入方案。
        val modelsSize = counter.count(modelsDir(context)) + counter.count(legacyAsrModelsDir(context))
        val ocrSize = counter.count(context.noBackupFilesDir)
        val speakerSize = counter.count(speakerDir(context))
        val buildSize = rimeBuildDirs(context).sumOf { counter.count(it) } + counter.count(rimeLogsDir(context))
        val builtinMarketSize = counter.count(File(marketDir(context), BUILTIN_PACKAGE_ID))
        val schemasSize = counter.count(rimeDir(context)) + builtinMarketSize
        val pluginsSize = counter.count(pluginsDir(context)) + counter.count(pluginIconsDir(context))
        val marketSize = counter.count(marketDir(context))
        // Only images neither fixed nor in a group: the row says it leaves those out, and clearing leaves them.
        val clipboardSize = clipboardDbFiles(context).sumOf { counter.count(it) } +
            ClipboardImages.unkeptFiles(context).sumOf { counter.count(it) }
        val logsSize = counter.count(logsDir(context)) + counter.count(feedbackRecordingsDir(context))
        val cacheSize = counter.count(context.cacheDir) + counter.count(context.externalCacheDir)
        val speechTuningSize = speechTuningDirs(context).sumOf { counter.count(it) }
        val personalHandwritingSize = personalHandwritingDirs(context).sumOf { counter.count(it) }
        val handwritingSamplesSize = handwritingSampleDirs(context).sumOf { counter.count(it) }
        val savedCaptionsSize = counter.count(savedCaptionsDir(context))
        val transcriptionsSize = counter.count(transcriptionsDir(context))
        val devExportsSize = devExportTargets(context.getExternalFilesDir(null)).sumOf { counter.count(it) }
        val otherSize = counter.count(context.dataDir)

        return filterVisibleCategories(
            listOf(
                Category(
                    id = ID_MODELS,
                    title = "离线模型",
                    description = "整句、手写和语音模型，清除后可重新下载",
                    sizeBytes = modelsSize,
                    clearable = true,
                    navigable = true,
                ),
                Category(
                    id = ID_SPEECH_TUNING,
                    title = "语音调优录音",
                    description = "本机保存的语音识别调优录音片段，删除不影响语音输入",
                    sizeBytes = speechTuningSize,
                    clearable = true,
                ),
                Category(
                    id = ID_PERSONAL_HANDWRITING,
                    title = "个人手写模型",
                    description = "导入本机的个人手写与公式模型，删除后改用内置或已下载模型",
                    sizeBytes = personalHandwritingSize,
                    clearable = true,
                ),
                Category(
                    id = ID_HANDWRITING_SAMPLES,
                    title = "手写训练样本",
                    description = "本机录制的训练笔迹样本与外置题库，删除不影响日常手写识别",
                    sizeBytes = handwritingSamplesSize,
                    clearable = true,
                ),
                Category(
                    id = ID_DEV_EXPORTS,
                    title = "导出快照与临时数据",
                    description = "导出的词库快照、触控统计与外部临时文件，可安全清理",
                    sizeBytes = devExportsSize,
                    clearable = true,
                ),
                Category(
                    id = ID_SAVED_CAPTIONS,
                    title = "已保存的字幕",
                    description = "实时字幕导出的本地文本记录",
                    sizeBytes = savedCaptionsSize,
                    clearable = true,
                ),
                Category(
                    id = ID_TRANSCRIPTIONS,
                    title = "录音转文字记录",
                    description = "本机保存的长录音与音视频转写文本及缓存音轨",
                    sizeBytes = transcriptionsSize,
                    clearable = true,
                ),
                Category(
                    id = ID_SCHEMA_CACHE,
                    title = "方案编译缓存",
                    description = "输入方案编译产物，清除后自动重建",
                    sizeBytes = buildSize,
                    clearable = true,
                ),
                Category(
                    id = ID_SCHEMAS,
                    title = "方案与词库",
                    description = "已安装的方案、个人词库和自定义配置",
                    sizeBytes = schemasSize,
                    clearable = false,
                ),
                Category(
                    id = ID_PLUGINS,
                    title = "插件",
                    description = "已安装的扩展插件，点此前往插件管理卸载",
                    sizeBytes = pluginsSize,
                    clearable = false,
                    navigable = true,
                ),
                Category(
                    id = ID_MARKET_PACKAGES,
                    title = "已下载方案包",
                    description = "方案市场缓存的安装包，删除不影响已安装方案",
                    sizeBytes = marketSize,
                    clearable = true,
                ),
                Category(
                    id = ID_CLIPBOARD,
                    title = "剪贴板历史",
                    description = "未固定且未分组的剪贴板记录与图片",
                    sizeBytes = clipboardSize,
                    clearable = true,
                ),
                Category(
                    id = ID_LOGS,
                    title = "日志",
                    description = "运行日志与问题反馈录制的日志（保留当日活跃文件）",
                    sizeBytes = logsSize,
                    clearable = true,
                ),
                Category(
                    id = ID_CACHE,
                    title = "缓存",
                    description = "图片与临时下载缓存，可安全清理",
                    sizeBytes = cacheSize,
                    clearable = true,
                ),
                Category(
                    id = ID_SPEAKER,
                    title = "说话人声纹",
                    description = "实时字幕区分说话人保存的声音特征，删除后可重新建立",
                    sizeBytes = speakerSize,
                    clearable = true,
                ),
                Category(
                    id = ID_OCR_MODELS,
                    title = "文字识别模型",
                    description = "随包解出的本地文字识别引擎资源",
                    sizeBytes = ocrSize,
                    clearable = false,
                ),
                Category(
                    id = ID_OTHER,
                    title = "其他数据",
                    description = "设置、联想词频和数据库",
                    sizeBytes = otherSize,
                    clearable = false,
                ),
            )
        )
    }

    internal fun filterVisibleCategories(all: List<Category>): List<Category> =
        all.filter { it.id !in OPTIONAL_CATEGORIES || it.sizeBytes > 0L }

    fun totalSize(categories: List<Category>): Long = categories.sumOf { it.sizeBytes }

    // ── 清除 ──

    /**
     * 清除指定类目（IO 耗时，须在后台线程调用）。
     * @return 是否有内容被清理（空目录清理也返回 true，UI 不区分）
     */
    fun clearCategory(context: Context, id: String): Boolean {
        return when (id) {
            ID_MODELS -> clearModels(context)
            ID_SCHEMA_CACHE -> clearSchemaCache(context)
            ID_CLIPBOARD -> {
                ClipboardManager.getInstance(context).clearClipboard()
                ClipboardImages.getInstance(context).clearUnkept()
                true
            }
            ID_LOGS -> clearLogs(context)
            ID_CACHE -> {
                val internalOk = deleteContents(context.cacheDir)
                val externalOk = context.externalCacheDir?.let(::deleteContents) ?: true
                internalOk && externalOk
            }
            ID_MARKET_PACKAGES -> clearMarketPackages(context)
            ID_SPEAKER -> deleteContents(speakerDir(context))
            ID_SPEECH_TUNING -> clearFileTargets(speechTuningDirs(context))
            ID_PERSONAL_HANDWRITING -> clearFileTargets(personalHandwritingDirs(context))
            ID_HANDWRITING_SAMPLES -> clearFileTargets(handwritingSampleDirs(context))
            ID_SAVED_CAPTIONS -> savedCaptionsDir(context)?.let(::deleteContents) ?: true
            ID_TRANSCRIPTIONS -> com.kingzcheung.xime.transcribe.TranscribeStore.clearAll(context)
            ID_DEV_EXPORTS -> clearDevExports(context.getExternalFilesDir(null))
            else -> false
        }
    }

    internal fun clearFileTargets(targets: List<File>): Boolean {
        var ok = true
        for (target in targets) {
            if (!target.exists()) continue
            val cleared = if (target.isDirectory) deleteContents(target) else target.delete()
            if (!cleared) ok = false
        }
        return ok
    }

    /** [extRoot] 下「导出快照与临时数据」认得的那几样（[DEV_EXPORT_ENTRIES]），只列存在的。 */
    internal fun devExportTargets(extRoot: File?): List<File> =
        if (extRoot == null) emptyList() else DEV_EXPORT_ENTRIES.map { File(extRoot, it) }.filter { it.exists() }

    /** 只删 [DEV_EXPORT_ENTRIES] 里写明的；外部目录里别的（专类目录、实测代价表、不认识的）一律留着。 */
    internal fun clearDevExports(extRoot: File?): Boolean {
        var ok = true
        for (target in devExportTargets(extRoot)) {
            if (!target.deleteRecursively()) ok = false
        }
        return ok
    }

    /**
     * 清除非内置的已下载方案包（与方案管理页"删除已下载"同语义）：
     * 已安装方案不受影响；builtin 目录是内置方案包（系统依赖），必须保留。
     * 逐个走 deleteSchemeArchive 以同步清理本地版本记录。
     */
    private fun clearMarketPackages(context: Context): Boolean {
        var ok = true
        marketDir(context).listFiles()?.forEach { pkg ->
            if (pkg.name == BUILTIN_PACKAGE_ID) return@forEach
            if (!SchemaManager.deleteSchemeArchive(context, pkg.name)) ok = false
        }
        return ok
    }

    private fun clearModels(context: Context): Boolean {
        var ok = true
        // 轻量版正在用的那一档整句模型留着（12-14 他：必定有整句模型），不算清除失败。
        val kept = ModelManager.getAllModels().filter { com.kingzcheung.xime.model.SentenceModelGuarantee.blocksDelete(context, it.id) }
        for (model in ModelManager.getAllModels()) {
            if (model in kept) continue
            if (!ModelManager.deleteModel(context, model)) ok = false
        }
        // 未知来源的残余模型目录（如旧版本残留）一并移除
        modelsDir(context).listFiles()?.forEach { dir ->
            if (kept.any { it.id == dir.name }) return@forEach
            if (!dir.deleteRecursively()) ok = false
        }
        if (!legacyAsrModelsDir(context).deleteRecursively()) ok = false
        return ok
    }

    /**
     * 清除 rime 编译产物与日志。必须同时复位部署标记：ensureDeployment 在
     * 部署 hash 命中时会直接跳过编译，build 缺失而 hash 残留会导致引擎无产物可用。
     */
    private fun clearSchemaCache(context: Context): Boolean {
        val ok = deleteContents(RimePaths.candidateBuild(context)) && deleteContents(rimeLogsDir(context))
        SettingsPreferences.setDeploymentHash(context, "")
        SettingsPreferences.setDeploymentDone(context, false)
        return ok
    }

    private fun clearLogs(context: Context): Boolean {
        // 当日活跃文件（各进程各一个）被 FileLogger 持有句柄，删除后空间不会释放且新日志丢失，保留
        val dir = logsDir(context)
        var ok = true
        dir.listFiles()?.forEach { f ->
            if (!FileLogger.isActiveLogName(f.name) && !f.delete()) ok = false
        }
        val recIds = feedbackRecordingsDir(context).listFiles()?.map { it.name }?.toSet().orEmpty()
        if (recIds.isNotEmpty()) {
            if (!deleteContents(feedbackRecordingsDir(context))) ok = false
            Feedbacks.remove(context, recIds)
        }
        FileLogger.i("StorageStats", "Logs cleared (kept today's active files)")
        return ok
    }

    /** 清空目录内容（保留目录本身），返回是否全部成功。 */
    private fun deleteContents(dir: File): Boolean {
        if (!dir.exists()) return true
        var ok = true
        dir.listFiles()?.forEach { f ->
            if (!f.deleteRecursively()) ok = false
        }
        return ok
    }
}
