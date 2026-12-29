package com.kingzcheung.xime.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.net.Uri
import com.kingzcheung.xime.BuildConfig
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 本地备份与恢复：备份包只写到用户用系统文件选择器选定的位置，不经过插件或服务器。
 *
 * 备份包格式（v2，兼容 v1：`_xime_backup/` 前缀外的条目一律视为 rime 目录相对路径）：
 * - `_xime_backup/manifest.json`                    格式版本、应用版本、是否含个人数据
 * - `_xime_backup/settings.json`                    设置项（kime_settings，类型保留，剔除设备状态键）
 * - `_xime_backup/prefs/<name>.json`                其他设置文件（[SETTINGS_PREFS]）
 * - `_xime_backup/files/<path>`                     filesDir 下的设置/学习文件（[isFilesEntry]）
 * - `_xime_backup/cells/<name>`                     导入、下载的分类词库（[isCellEntry]），不论是否勾选个人数据
 * - `_xime_backup/cell_extras/<name>`               同上，导入词库另存的中英混合词和笔画词（[isCellExtraEntry]）；旧版恢复会跳过
 * - `_xime_backup/clipboard.json`                   剪贴板文字记录（[ClipboardExport] 的 JSON，见 [clipboardBackupItems]），
 *   恢复时合并进剪贴板，已有的不重复；旧版恢复不认识这个条目，会跳过
 * - `_xime_backup/typing_stats.txt`                打字统计（只有数字，[TYPING_STATS_ENTRY]），总会带；恢复时合并进现在的统计，
 *   同一份备份恢复几次不会重复加（[com.kingzcheung.xime.stats.TypingStats.restoreBackup]）；旧版恢复会跳过
 * - 包根的 rime 文件：`*.custom.yaml`、自定义布局方案、themes/ 背景图；
 *   勾选个人数据时另含 userdb（自造词与调频）、自定义短语与个人词库
 * - v1 的插件条目（plugin_configs/、plugins.xml、plugins/）仍可恢复，本地备份不再生成
 * - 以后的版本换了前缀和几个名字（[NewerBackupNames]）：读备份包的地方都先经过 [incomingEntry]，那样的备份包这一版也恢复得了
 *
 * 恢复走 [BackupRestoreTransaction]：先完整校验再落盘，失败回滚。
 */
object BackupManager {

    private const val TAG = "BackupManager"

    /** 备份包内元数据条目前缀（保留字，rime 目录不应有同名顶层文件）。 */
    const val META_PREFIX = "_xime_backup/"

    /** 备份包里的条目名：以后的版本用新前缀（[NewerBackupNames.META_PREFIX]）写的元数据条目当成 [META_PREFIX] 的，别的原样。读备份包的地方都先经过它。 */
    internal fun incomingEntry(name: String): String =
        if (name.startsWith(NewerBackupNames.META_PREFIX)) META_PREFIX + name.removePrefix(NewerBackupNames.META_PREFIX) else name

    const val FORMAT_VERSION = 2

    /** 设置项 SharedPreferences 文件名（SettingsPreferences.PREFS_NAME，此处避免依赖私有常量）。 */
    internal const val PREFS_NAME_SETTINGS = "kime_settings"

    /** 除 kime_settings 外随备份保存的设置文件（字幕显示、手写公式模式、模型下载源）。 */
    internal val SETTINGS_PREFS = listOf("caption_mode", "handwriting", "model_download_source")

    /**
     * 只带其中几个键的设置文件：clipboard_board 里还存着固定条目（pins），备份只带卡片文字大小、平铺/列表和图片占用上限。
     * card_max_lines 只为旧备份里的「1 行」恢复成列表（12-07 起行数、图片高度、张数都不再是设置）。
     */
    internal val PARTIAL_PREFS = mapOf("clipboard_board" to setOf("card_max_lines", "card_text_percent", "list_layout", "image_cache_mb"))

    /** 只留 [keys] 里的键（[prefsToJson] 格式）。 */
    internal fun keepKeys(json: String, keys: Set<String>): String {
        val root = org.json.JSONObject(json)
        root.keys().asSequence().toList().filter { it !in keys }.forEach { root.remove(it) }
        return root.toString()
    }

    /** 描述本机部署/安装状态或指向未备份插件的键：导出不写，导入不覆盖（另含 `device_` 前缀的本机硬件判定和 [BOTTOM_CALIBRATION_KEYS]）。 */
    internal val DEVICE_STATE_KEYS = setOf(
        "deployment_done", "builtin_schemas_merged", "deployment_hash", "rime_assets_version",
        "setup_completed", "installed_market_ids", "stt_online_plugin_id",
        "clipboard_sync_enabled", "clipboard_sync_plugin_id", "backup_plugin_id"
    )

    private const val MAX_ARCHIVE_BYTES = 256L * 1024 * 1024

    private val BACKUP_SUBDIRS = setOf("learning-profiles", "handwriting_templates", "handwriting_training")

    private val HANDWRITING_FILES = setOf(
        "handwriting_templates/latin.json", "handwriting_templates/kana_och.json", "handwriting_training/samples.jsonl")

    /** filesDir 下允许经 `_xime_backup/files/` 往返的文件。 */
    internal fun isFilesEntry(relative: String, personal: Boolean): Boolean = when {
        relative == "custom-keyboard-layouts.json" -> true
        relative == DoublePinyinSchemes.FILE -> true
        relative == "user_ngram_cache.json" -> personal
        relative.startsWith("learning-profiles/") && relative.endsWith(".json") &&
            relative.count { it == '/' } == 1 -> personal
        // 手写：边写边学的模板和训练页录的样本
        relative in HANDWRITING_FILES -> personal
        else -> false
    }

    /** 剪贴板记录在备份包里的条目。 */
    internal const val CLIPBOARD_ENTRY = META_PREFIX + "clipboard.json"
    internal const val QUICK_PHRASES_ENTRY = META_PREFIX + "quick_phrases.json"

    /**
     * 备份带哪些剪贴板记录（用户 11-11 转述「备份不包括剪贴板」）：固定的和分组里的总是带；普通历史只在打开
     * 「包含剪贴板历史」时带。记下的密码（敏感）一律不带；图片不带（存在缓存目录，系统随时可能清）。
     */
    internal fun clipboardBackupItems(items: List<com.kingzcheung.xime.clipboard.ClipboardItem>, includeHistory: Boolean,
        inGroup: (com.kingzcheung.xime.clipboard.ClipboardItem) -> Boolean): List<com.kingzcheung.xime.clipboard.ClipboardItem> =
        com.kingzcheung.xime.clipboard.ClipboardExport.order(
            items.filter { !it.sensitive && (includeHistory || it.isPinned || inGroup(it)) }, includePinned = true)

    /** 本机要备份的剪贴板记录，写成 JSON；没有可带的或读不到时为 null（不影响其余备份）。 */
    private fun clipboardBackupJson(context: Context, includeHistory: Boolean): String? = runCatching {
        val groups = com.kingzcheung.xime.clipboard.ClipboardGroupStore.getInstance(context).state.value
        val all = kotlinx.coroutines.runBlocking {
            com.kingzcheung.xime.clipboard.ClipboardManager.getInstance(context).exportItems()
        }
        val items = clipboardBackupItems(all, includeHistory) { groups.groupOf("text:${it.id}") != null }
        if (items.isEmpty()) return@runCatching null
        java.io.StringWriter().also { out ->
            com.kingzcheung.xime.clipboard.ClipboardExport.write(items,
                com.kingzcheung.xime.clipboard.ClipboardExportFormat.JSON, out, System.currentTimeMillis()) { item ->
                groups.groupOf("text:${item.id}")?.name
            }
        }.toString()
    }.onFailure { Log.w(TAG, "clipboard backup skipped", it) }.getOrNull()

    /** 备份包里的剪贴板记录；没有（旧备份）或太大时为 null。 */
    internal fun clipboardEntry(bytes: ByteArray): String? =
        metaTextEntry(bytes, CLIPBOARD_ENTRY, com.kingzcheung.xime.clipboard.ClipboardImport.MAX_FILE_BYTES.toLong())

    /**
     * 打字统计在备份包里的条目（用户 12-13 转述：1.16.10 回退要卸载重装，统计全没了，备份里也没有）。
     * 只有计数，没有打过的文字，所以不看「包含词库和学习记录」，总会带。不放进 `files/`：旧版恢复见到不认识的 `files/` 条目会整包报错，
     * 放在元数据根下旧版会跳过。恢复不走文件覆盖：统计在输入法进程内存里，盖了文件也会被下一次写盘盖回去，改由 [importBackup] 合并。
     */
    internal const val TYPING_STATS_ENTRY = META_PREFIX + "typing_stats.txt"

    /** 备份包里的打字统计文本；旧备份没有、或大得不像统计时为 null。 */
    internal fun typingStatsEntry(bytes: ByteArray): String? = metaTextEntry(bytes, TYPING_STATS_ENTRY, MAX_TYPING_STATS_BYTES)

    /** 打字统计文件正常几十 KB（按天明细最多 400 天），超过这个就不认。 */
    private const val MAX_TYPING_STATS_BYTES = 4L * 1024 * 1024

    /** 本机打字统计写成备份条目；没有统计或读不到时为 null（不影响其余备份）。 */
    private fun typingStatsBackupText(context: Context): String? = runCatching {
        com.kingzcheung.xime.stats.TypingStats.backupText(context)
    }.onFailure { Log.w(TAG, "typing stats backup skipped", it) }.getOrNull()

    private fun metaTextEntry(bytes: ByteArray, entryName: String, maxBytes: Long): String? =
        ZipInputStream(bytes.inputStream()).use { input ->
            generateSequence { input.nextEntry }.firstOrNull { incomingEntry(it.name) == entryName } ?: return null
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                out.write(chunk, 0, read)
                if (out.size() > maxBytes) return null
            }
            out.toString(Charsets.UTF_8.name())
        }

    /** 分类词库目录（[CellDictionaryManager.store]）。 */
    internal const val CELLS_DIR = "cell-dictionaries"

    /**
     * 导入、下载的分类词库：词库文件、英文词表、启用状态和词条更新。随 APK 的内置词库不带，装好会自己补上。
     * 放在 `_xime_backup/cells/` 下：旧版恢复不认识这个目录会跳过，新备份在旧版上其余内容照样能恢复。
     */
    internal fun isCellEntry(name: String): Boolean =
        !name.contains('/') && !name.contains('\\') && !name.startsWith("cell_builtin_") && (name == "state.json" ||
            (name.startsWith("cell_") && (name.endsWith(".dict.yaml") || name.endsWith(".en.txt"))) ||
            (name.startsWith("word-updates-") && name.endsWith(".json")))

    /**
     * 导入词库里另存的两份词表：中英混合词（`*.mixed.txt`，U盘、B站）和笔画词库（`*.stroke.txt`）。
     * 放在 `_xime_backup/cell_extras/` 下，不放进 `cells/`：1.16.13 及以前恢复时见到 `cells/` 里不认识的文件
     * 会让整份备份恢复失败，见到不认识的目录只会跳过。
     */
    internal fun isCellExtraEntry(name: String): Boolean =
        !name.contains('/') && !name.contains('\\') && !name.startsWith("cell_builtin_") &&
            name.startsWith("cell_") && (name.endsWith(".mixed.txt") || name.endsWith(".stroke.txt"))

    /** rime 目录中属于设置（总是导出）的文件。 */
    internal fun isRimeSettingsFile(relative: String): Boolean =
        (!relative.contains('/') && relative.endsWith(".custom.yaml")) ||
            (!relative.contains('/') && relative.startsWith("custom_pinyin_") && relative.endsWith(".schema.yaml")) ||
            relative.startsWith("themes/")

    /** rime 目录中属于个人词库与学习数据的文件。 */
    internal fun isRimePersonalFile(relative: String): Boolean {
        val first = relative.substringBefore('/')
        // leveldb 的锁和运行日志不是数据，恢复时覆盖反而有害
        if (first.endsWith(".userdb")) return relative.substringAfterLast('/') !in setOf("LOCK", "LOG", "LOG.old")
        // 日语 azooKey 的学习记录（词典本身随 APK，不备份）
        if (relative.startsWith("azookey/memory/")) return true
        if (relative.contains('/')) return false
        return relative.endsWith(".userdb.txt") ||
            (relative.startsWith("custom_phrase") && relative.endsWith(".txt")) ||
            relative == "cyime_pins.txt" || relative == EnglishWordMemory.FILE_NAME || relative == EnglishWordMemory.DEMOTED_FILE_NAME ||
            // 删掉的现算整句（同一串编码不再首选，SentenceBlockList）
            relative == SentenceBlockList.FILE_NAME ||
            // 设置页「删掉的候选」：旧版本长按删掉、现在还屏蔽着的候选（九键、26 键各一份）
            relative == LegacySuppression.FILE_NAME || relative == LegacySuppression.RELEASED_NAME ||
            relative == "cyime-hidden-candidates.txt" ||
            // 补充词库生成的 user_cyime_cells_* 由补充词库设置重建，不算个人词库
            (relative.startsWith("user_") && !relative.startsWith("user_cyime_cells_") && relative.endsWith(".dict.yaml"))
    }

    /** 列出本地备份要写入的文件：条目名 → 源文件（纯 JVM，便于单测）。 */
    internal fun localBackupFiles(filesDir: File, includePersonal: Boolean): List<Pair<String, File>> {
        val result = mutableListOf<Pair<String, File>>()
        val rimeDir = File(filesDir, "rime")
        rimeDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = file.relativeTo(rimeDir).path.replace('\\', '/')
            if (isRimeSettingsFile(relative) || (includePersonal && isRimePersonalFile(relative))) {
                result += relative to file
            }
        }
        filesDir.walkTopDown()
            .onEnter { it == filesDir || (it.parentFile == filesDir && it.name in BACKUP_SUBDIRS) }
            .filter { it.isFile }
            .forEach { file ->
                val relative = file.relativeTo(filesDir).path.replace('\\', '/')
                if (isFilesEntry(relative, includePersonal)) result += (META_PREFIX + "files/" + relative) to file
            }
        File(filesDir, CELLS_DIR).listFiles().orEmpty()
            .filter { it.isFile && isCellEntry(it.name) }
            .forEach { result += (META_PREFIX + "cells/" + it.name) to it }
        File(filesDir, CELLS_DIR).listFiles().orEmpty()
            .filter { it.isFile && isCellExtraEntry(it.name) }
            .forEach { result += (META_PREFIX + "cell_extras/" + it.name) to it }
        com.kingzcheung.xime.service.CustomKeySounds.dir(filesDir).listFiles().orEmpty()
            .filter { it.isFile && com.kingzcheung.xime.service.CustomKeySounds.isBackupEntry(it.name) }
            // 恢复时会校验每个音效文件，一个坏的（导入时断电留下的空文件）会让整份备份恢复不了：坏的不导出。
            .filter { runCatching { com.kingzcheung.xime.service.CustomKeySounds.validateBackupFile(it.name, it) }.isSuccess }
            .forEach { result += (META_PREFIX + "key_sounds/" + it.name) to it }
        return result.sortedBy { it.first }
    }

    /**
     * 选词记录（`*.userdb`，leveldb 目录）在输入法开着时一直在写：拷到一半赶上它整理文件，包里就缺了新文件，
     * 导出照样说成功，恢复时才发现记录坏了。先整份拷到 [temp]，拷完核对目录没换过文件，换过就重拷；
     * 日志文件只会往后加，加了不算变（leveldb 自己会丢掉末尾没写完的那条）。一直在变时报错，不写出坏备份。
     */
    internal fun copyUserDbs(
        files: List<Pair<String, File>>,
        temp: File,
        copy: (File, File) -> Unit = { from, to -> from.copyTo(to, overwrite = true) },
    ): List<Pair<String, File>> {
        fun isUserDb(name: String) = !name.startsWith(META_PREFIX) && name.substringBefore('/').endsWith(".userdb") && '/' in name
        val (databases, others) = files.partition { isUserDb(it.first) }
        var folder = 0
        val copied = databases.groupBy { it.first.substringBeforeLast('/') }.flatMap { (prefix, entries) ->
            val source = entries.firstOrNull()?.second?.parentFile ?: throw java.io.IOException("找不到选词记录 $prefix")
            fun state() = source.listFiles().orEmpty().filter { it.isFile && isRimePersonalFile("$prefix/${it.name}") }
                .associate { it.name to if (it.name.endsWith(".log")) null else it.length() to it.lastModified() }
            val target = File(temp, "${folder++}")
            check(target.mkdirs()) { "无法创建备份暂存目录" }
            repeat(USER_DB_COPY_ATTEMPTS) {
                target.listFiles().orEmpty().forEach { it.delete() }
                val before = state()
                val complete = try {
                    before.keys.forEach { name -> copy(File(source, name), File(target, name)) }
                    true
                } catch (gone: java.io.IOException) {
                    // 拷的时候被整理掉了才重来；文件还在却读不出（存储满、损坏）照实报。
                    if (state() == before) throw gone
                    false
                }
                if (complete && state() == before) return@flatMap before.keys.map { "$prefix/$it" to File(target, it) }
            }
            throw java.io.IOException("选词记录正在写入，请稍后再备份")
        }
        return (others + copied).sortedBy { it.first }
    }

    private const val USER_DB_COPY_ATTEMPTS = 5

    /** 删掉 [copyUserDbs] 的暂存：只有自己建的两层（每个词库一个文件夹，里面只有拷来的文件），不递归。 */
    private fun deleteUserDbCopies(temp: File) {
        temp.listFiles().orEmpty().forEach { folder ->
            folder.listFiles().orEmpty().forEach { it.delete() }
            folder.delete()
        }
        temp.delete()
    }

    /**
     * 底部位置、留白、调低和键盘量到的底部诊断是按这台机器的导航方式和屏幕定的：
     * 带到别的机器上就是错的（12-13 群友：手机导出的设置导进 OPPO 平板，没调过却带着手机的「留白 11 dp」，
     * 横屏键盘底下时有时无一条白线）。导出不写，导入不覆盖，换机器后按新机器自动判断。
     * 横竖屏分开记的值带 `@portrait`/`@landscape` 后缀，一起算。
     */
    private val BOTTOM_CALIBRATION_KEYS = setOf(
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_PADDING_DP,
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_LOWERING_DP,
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_EDGE_LOWERING_DP,
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_LOWERING_LIMIT_DP,
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_DIAGNOSTIC,
        SettingsPreferences.KEY_KEYBOARD_BOTTOM_POSITION,
        SettingsPreferences.KEY_EDGE_TO_EDGE_KEYBOARD,
    )

    internal fun isBottomCalibrationKey(key: String): Boolean =
        key.substringBefore('@') in BOTTOM_CALIBRATION_KEYS

    internal fun stripDeviceState(json: String): String {
        val root = org.json.JSONObject(json)
        root.keys().asSequence().toList()
            .filter { it in DEVICE_STATE_KEYS || it.startsWith("device_") || isBottomCalibrationKey(it) }
            .forEach { root.remove(it) }
        return root.toString()
    }

    /** 关闭「包含词库和学习记录」导出时，一并剔除存在主设置里的外语/直上屏选词学习键。 */
    internal fun stripPersonalLearningPrefs(json: String): String {
        val root = org.json.JSONObject(json)
        root.keys().asSequence().toList()
            .filter(com.kingzcheung.xime.association.DirectWordLearning::isLearningPrefKey)
            .forEach { root.remove(it) }
        return root.toString()
    }

    /**
     * 写本地备份包到 [output]，返回写入的文件数（不含设置 JSON）。[clipboard]：剪贴板记录 JSON，null 不写；
     * [typingStats]：打字统计文本（[TYPING_STATS_ENTRY]），null 不写。
     */
    fun writeLocalBackup(context: Context, output: OutputStream, includePersonal: Boolean, clipboard: String? = null,
        typingStats: String? = null): Int {
        val settingsPrefs = context.getSharedPreferences(PREFS_NAME_SETTINGS, Context.MODE_PRIVATE)
        if (!KeySettingsBackup.canonical(prefsToJson(settingsPrefs))) {
            runCatching {
                KeysConfigHelper.loadConfig(context)
                LetterSwipeBindings.load(context, false)
            }
        }
        val strippedSettings = stripDeviceState(prefsToJson(settingsPrefs))
        val settings = if (includePersonal) strippedSettings else stripPersonalLearningPrefs(strippedSettings)
        val keySnapshot = KeySettingsBackup.canSnapshotInArchive(settings)
        val temp = File(context.cacheDir, "backup-${java.util.UUID.randomUUID()}")
        return try {
            val files = copyUserDbs(localBackupFiles(context.filesDir, includePersonal), temp)
            writeArchive(context, output, includePersonal, settings, keySnapshot, files, clipboard, typingStats)
        } finally {
            deleteUserDbCopies(temp)
        }
    }

    private fun writeArchive(context: Context, output: OutputStream, includePersonal: Boolean, settings: String,
        keySnapshot: Boolean, files: List<Pair<String, File>>, clipboard: String?, typingStats: String?): Int {
        ZipOutputStream(output).use { zos ->
            fun put(name: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(name)); zos.write(bytes); zos.closeEntry()
            }
            val manifest = org.json.JSONObject()
                .put("app", "NoIME")
                .put("format", FORMAT_VERSION)
                .put("versionName", BuildConfig.VERSION_NAME)
                .put("versionCode", BuildConfig.VERSION_CODE)
                .put("createdAt", System.currentTimeMillis())
                .put("personalData", includePersonal)
            if (keySnapshot) manifest.put("keySettingsSnapshot", KeySettingsBackup.SNAPSHOT_VERSION)
            put(META_PREFIX + "manifest.json", manifest.toString(2).toByteArray(Charsets.UTF_8))
            put(META_PREFIX + "settings.json", settings.toByteArray(Charsets.UTF_8))
            SETTINGS_PREFS.forEach { name ->
                val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                if (prefs.all.isNotEmpty()) put(META_PREFIX + "prefs/$name.json", prefsToJson(prefs).toByteArray(Charsets.UTF_8))
            }
            PARTIAL_PREFS.forEach { (name, keys) ->
                val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                if (prefs.all.keys.any { it in keys })
                    put(META_PREFIX + "prefs/$name.json", keepKeys(prefsToJson(prefs), keys).toByteArray(Charsets.UTF_8))
            }
            clipboard?.let { put(CLIPBOARD_ENTRY, it.toByteArray(Charsets.UTF_8)) }
            runCatching {
                val phrasesJson = com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(context).exportJson()
                put(QUICK_PHRASES_ENTRY, phrasesJson.toByteArray(Charsets.UTF_8))
            }.onFailure { Log.w(TAG, "quick phrases backup skipped", it) }
            typingStats?.let { put(TYPING_STATS_ENTRY, it.toByteArray(Charsets.UTF_8)) }
            files.forEach { (name, file) ->
                zos.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        Log.i(TAG, "Local backup written: files=${files.size} personal=$includePersonal")
        return files.size
    }

    /** 导出到用户选择的文档 Uri。 */
    fun exportTo(context: Context, uri: Uri, includePersonal: Boolean, includeClipboardHistory: Boolean = false): Result<Int> = runCatching {
        val clipboard = clipboardBackupJson(context, includeClipboardHistory)
        val typingStats = typingStatsBackupText(context)
        // 先在本机写完整，再动用户选的文件：选的常是上一份备份，边做边写时中途失败，旧的那份也毁了。
        val archive = File.createTempFile("backup-", ".zip", context.cacheDir)
        try {
            val count = archive.outputStream().buffered().use { writeLocalBackup(context, it, includePersonal, clipboard, typingStats) }
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入所选位置")
            output.use { out -> archive.inputStream().use { it.copyTo(out) } }
            count
        } finally {
            archive.delete()
        }
    }.onFailure { Log.e(TAG, "exportTo failed", it) }

    /** 备份包字节，内容和「导出备份」一样（WebDAV 上传用）。 */
    fun archiveBytes(context: Context, includePersonal: Boolean, includeClipboardHistory: Boolean): ByteArray {
        val clipboard = clipboardBackupJson(context, includeClipboardHistory)
        val typingStats = typingStatsBackupText(context)
        return java.io.ByteArrayOutputStream().also { writeLocalBackup(context, it, includePersonal, clipboard, typingStats) }.toByteArray()
    }

    /** 从别处（WebDAV）下载的备份包：太大或不是 CyIME 备份时拒绝，和 [readBackup] 同一条规矩。 */
    fun checkDownloadedBackup(bytes: ByteArray): ByteArray {
        require(bytes.size <= MAX_ARCHIVE_BYTES) { "备份文件过大" }
        require(isCyimeBackup(bytes)) { unrecognizedBackupMessage(bytes, downloaded = true) }
        return bytes
    }

    /** 读取用户选择的备份包；不是 CyIME 备份时拒绝，避免把任意 zip 解进 rime 目录。 */
    fun readBackup(context: Context, uri: Uri): Result<ByteArray> = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                require(total <= MAX_ARCHIVE_BYTES) { "备份文件过大" }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: error("无法读取所选文件")
        require(isCyimeBackup(bytes)) { unrecognizedBackupMessage(bytes) }
        bytes
    }

    internal fun isKeySettingsBackupJson(bytes: ByteArray): Boolean =
        detectJsonBackupKind(bytes) == KeySettingsBackup.FORMAT

    internal fun isPortableBackupJson(bytes: ByteArray): Boolean =
        detectJsonBackupKind(bytes) == PORTABLE_JSON_KIND

    /** 「跨端备份（JSON）」的类型名（[detectJsonBackupKind]）。 */
    internal const val PORTABLE_JSON_KIND = "cyime-portable"

    /**
     * 用户在「从备份恢复」里选的文件是不是那两种 JSON 备份（[KeySettingsBackup.FORMAT] / [PORTABLE_JSON_KIND]）；手机 ZIP 备份或认不出时 null。
     * 12-13 P0 排查：1.16.11 只读一次 read()、只认 64 KB 以内的 JSON，大一点的按键备份、跨端备份不会自动分流，
     * read() 一次读不满时小文件也认不出。这里循环读满：开头是 ZIP（PK）立刻停；不是 `{` 开头的也立刻停；
     * 是 JSON 就读到 [PortableBackup.MAX_BYTES] 为止（各自的读取再按各自上限校验）。
     */
    internal fun probeJsonBackupKind(input: java.io.InputStream): String? {
        val head = readUpTo(input, 4)
        if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return null
        val first = head.firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() &&
            it != '\t'.code.toByte() && it != 0xEF.toByte() && it != 0xBB.toByte() && it != 0xBF.toByte() }
        if (first != null && first != '{'.code.toByte()) return null
        val all = head + readUpTo(input, PortableBackup.MAX_BYTES - head.size + 1)
        if (all.size > PortableBackup.MAX_BYTES) return null
        return detectJsonBackupKind(all)
    }

    /** 读到 [limit] 字节或读完为止；read() 一次不保证读满，要循环。 */
    internal fun readUpTo(input: java.io.InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val read = input.read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (read < 0) break
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }

    private fun detectJsonBackupKind(bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > PortableBackup.MAX_BYTES) return null
        val firstNonWs = bytes.firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() &&
            it != '\r'.code.toByte() && it != '\t'.code.toByte() && it != 0xEF.toByte() &&
            it != 0xBB.toByte() && it != 0xBF.toByte() } ?: return null
        if (firstNonWs != '{'.code.toByte()) return null
        return runCatching {
            val root = org.json.JSONObject(bytes.toString(Charsets.UTF_8))
            when {
                root.optString("format") == KeySettingsBackup.FORMAT -> KeySettingsBackup.FORMAT
                root.has("schema") && root.has("phrases") -> PORTABLE_JSON_KIND
                else -> null
            }
        }.getOrNull()
    }

    internal fun unrecognizedBackupMessage(bytes: ByteArray, downloaded: Boolean = false): String = when (detectJsonBackupKind(bytes)) {
        KeySettingsBackup.FORMAT ->
            "所选文件是「自定义按键备份」（.cyime-keys.json），请使用下方「自定义按键备份 → 导入按键」恢复"
        PORTABLE_JSON_KIND ->
            "所选文件是「跨端备份（JSON）」，请使用下方「跨端备份（JSON） → 导入 JSON」恢复"
        else -> if (downloaded) "此文件不是有效的 CyIME 备份" else "所选文件不是 CyIME 备份"
    }

    internal fun isCyimeBackup(bytes: ByteArray): Boolean = runCatching {
        ZipInputStream(bytes.inputStream()).use { input ->
            generateSequence { input.nextEntry }.any { incomingEntry(it.name) == META_PREFIX + "settings.json" }
        }
    }.getOrDefault(false)

    /**
     * 恢复后重新部署 Rime 并刷新自定义布局缓存，使设置立即生效。
     * 12-13 P0 排查：以前文件写进去以后布局或方案加载失败，只报「已写入，但…失败」，坏设置留在机器上，键盘可能就此起不来。
     * 现在写进去之前的文件和设置留一份（[BackupRestoreTransaction.Receipt]），加载或部署失败就整份退回去再部署一次，
     * 报「恢复失败，已退回恢复前的设置」。全部成功才算恢复完成。
     */
    suspend fun importBackup(context: Context, bytes: ByteArray): Result<Unit> {
        val receipt = restoreArchiveKeepingUndo(context, bytes).getOrElse { return Result.failure(it) }
        val reloadFailure = runCatching { reloadAfterRestore(context) }.exceptionOrNull()
        val deployed = reloadFailure == null &&
            runCatching { com.kingzcheung.xime.rime.RimeConfigHelper.redeploy(context) }.getOrDefault(false)
        if (reloadFailure == null && deployed) {
            receipt.discard()
            mergeClipboardAfterRestore(context, bytes)
            return Result.success(Unit)
        }
        val why = reloadFailure?.let { "布局或按键配置加载失败：${it.message ?: it.javaClass.simpleName}" } ?: "输入方案重新部署失败"
        Log.w(TAG, "restore rolled back: $why", reloadFailure)
        val undone = com.kingzcheung.xime.rime.RimeEngine.getInstance().restoreUserData { receipt.rollback() }
        val rollbackReloadOk = runCatching { reloadAfterRestore(context) }
            .onFailure { Log.w(TAG, "reload after rollback failed", it) }
            .isSuccess
        val rollbackDeployed = rollbackReloadOk &&
            runCatching { com.kingzcheung.xime.rime.RimeConfigHelper.redeploy(context) }
                .onFailure { Log.w(TAG, "redeploy after rollback failed", it) }
                .getOrDefault(false)
        return Result.failure(Exception(rollbackFailureMessage(why, undone, rollbackDeployed)))
    }

    internal fun rollbackFailureMessage(why: String, undone: Result<Unit>, rollbackDeployed: Boolean): String = when {
        undone.isFailure -> "恢复失败（$why），退回恢复前的设置也没成功：${undone.exceptionOrNull()?.message ?: "未知错误"}"
        rollbackDeployed -> "恢复失败（$why），已退回恢复前的设置，键盘照旧可用"
        else -> "恢复失败（$why），已退回恢复前的设置，但输入方案重新部署未完成，请重启输入法或手动重新部署"
    }

    private fun reloadAfterRestore(context: Context) {
        com.kingzcheung.xime.association.DirectWordLearning.clearCache()
        CustomKeyboardLayouts.load(context)
        // 自定义双拼只备份键位表，方案文件按它重新生成。
        DoublePinyinSchemes.install(context, SchemaManager.getRimeDir(context))
        KeysConfigHelper.loadConfig(context)
        com.kingzcheung.xime.service.CustomKeySounds.bumpRevision(context)
    }

    /** 剪贴板记录、打字统计合并进来，已有的不重复；这一步失败不算恢复失败。只在恢复成功后做（合并的记录退不回去）。 */
    private suspend fun mergeClipboardAfterRestore(context: Context, bytes: ByteArray) {
        runCatching {
            clipboardEntry(bytes)?.let { json ->
                com.kingzcheung.xime.clipboard.ClipboardManager.getInstance(context)
                    .importItems(com.kingzcheung.xime.clipboard.ClipboardImport.parse(json))
            }
        }.onFailure { Log.w(TAG, "restore clipboard failed", it) }
        runCatching {
            metaTextEntry(bytes, QUICK_PHRASES_ENTRY, 4L * 1024 * 1024)?.let { json ->
                com.kingzcheung.xime.phrases.QuickPhraseStore.getInstance(context).importJson(json, merge = true)
            }
        }.onFailure { Log.w(TAG, "restore quick phrases failed", it) }
        // 打字统计合并进现在的（不覆盖，重装后新打的不丢）；这一步失败也不算恢复失败。
        runCatching {
            typingStatsEntry(bytes)?.let { com.kingzcheung.xime.stats.TypingStats.restoreBackup(context, it) }
        }.onFailure { Log.w(TAG, "restore typing stats failed", it) }
    }

    internal fun preferenceStore(context: Context): BackupPreferenceStore = object : BackupPreferenceStore {
        override fun validate(json: ByteArray) { parsePrefs(json) }
        override fun snapshot(name: String) = prefsToJson(context.getSharedPreferences(name, Context.MODE_PRIVATE)).toByteArray()
        override fun restore(name: String, json: ByteArray, replace: Boolean, replaceKeyPrefs: Boolean) {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            // 回滚快照（replace）原样写回；备份内容不覆盖本机部署状态
            val data = when {
                replace -> json
                name == PREFS_NAME_SETTINGS -> stripDeviceState(json.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                // 只认允许的键，备份包写不进固定条目
                name in PARTIAL_PREFS -> keepKeys(json.toString(Charsets.UTF_8), PARTIAL_PREFS.getValue(name)).toByteArray(Charsets.UTF_8)
                else -> json
            }
            val removeKeys = if (replaceKeyPrefs && name == PREFS_NAME_SETTINGS && !replace) {
                KeySettingsBackup.replacedKeys(prefs.all.keys, parsePrefs(data).keys)
            } else {
                emptySet()
            }
            restorePrefsJson(prefs, data, replace, removeKeys)
            if (name == PREFS_NAME_SETTINGS) {
                com.kingzcheung.xime.association.DirectWordLearning.clearCache()
            }
        }
    }

    /** 和 [restoreArchive] 一样写进去，但留着写之前的文件和设置，调用方确认能用了再 [BackupRestoreTransaction.Receipt.discard]。 */
    internal fun restoreArchiveKeepingUndo(context: Context, bytes: ByteArray): Result<BackupRestoreTransaction.Receipt> {
        val filesDir = context.filesDir
        val store = preferenceStore(context)
        var receipt: BackupRestoreTransaction.Receipt? = null
        return com.kingzcheung.xime.rime.RimeEngine.getInstance().restoreUserData {
            BackupRestoreTransaction.begin(filesDir, store, bytes).map { receipt = it }
        }.map { receipt ?: error("恢复没有留下回退记录") }
            .onFailure { e -> Log.e(TAG, "restoreArchiveKeepingUndo failed", e) }
    }

    /** 校验 zip 条目路径并解压覆盖（rime 文件 + META 元数据路由），Android 入口。 */
    fun restoreArchive(context: Context, bytes: ByteArray): Result<Unit> {
        val filesDir = context.filesDir
        val store = preferenceStore(context)
        return com.kingzcheung.xime.rime.RimeEngine.getInstance().restoreUserData {
            BackupRestoreTransaction.restore(filesDir, store, bytes)
        }.onSuccess {
            Log.i(TAG, "Restore done -> ${filesDir.path}")
        }.onFailure { e ->
            Log.e(TAG, "restoreArchive failed", e)
        }
    }

    // ---- prefs 备份/恢复（JSON，类型保留：b/i/l/f/s/ss） ----

    /** 序列化 prefs 全部键值（插件配置值为密文字符串，原样存取，不在备份链路解密）。 */
    fun prefsToJson(prefs: SharedPreferences): String {
        val root = org.json.JSONObject()
        for ((key, value) in prefs.all) {
            val entry = org.json.JSONObject()
            when (value) {
                is Boolean -> entry.put("t", "b").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Long -> entry.put("t", "l").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is String -> entry.put("t", "s").put("v", value)
                is Set<*> -> entry.put("t", "ss").put("v", org.json.JSONArray(value))
                else -> continue
            }
            root.put(key, entry)
        }
        return root.toString()
    }

    /** 按 [prefsToJson] 的类型标注恢复 prefs（合并写，不删除备份中不存在的新增键）。 */
    internal fun parsePrefs(json: ByteArray): Map<String, Any> {
        val root = org.json.JSONObject(json.toString(Charsets.UTF_8))
        return root.keys().asSequence().associateWith { key ->
            val entry = root.getJSONObject(key)
            when (entry.getString("t")) {
                "b" -> entry.getBoolean("v")
                "i" -> entry.getInt("v")
                "l" -> entry.getLong("v")
                "f" -> entry.getDouble("v").toFloat()
                "s" -> entry.getString("v")
                "ss" -> entry.getJSONArray("v").let { arr ->
                    (0 until arr.length()).mapTo(mutableSetOf()) { arr.getString(it) }
                }
                else -> error("不支持的设置类型: $key")
            }
        }
    }

    fun restorePrefsJson(
        prefs: SharedPreferences,
        json: ByteArray,
        replace: Boolean = false,
        removeKeys: Set<String> = emptySet(),
    ) {
        val values = parsePrefs(json)
        val editor = prefs.edit()
        if (replace) editor.clear()
        removeKeys.forEach { editor.remove(it) }
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        check(editor.commit()) { "写入设置失败" }
    }

    /** 文件管理导出的设置条目；插件配置可能含密码，插件及其注册表一律不打包。 */
    internal fun collectMetaEntries(context: Context): List<Pair<String, ByteArray>> {
        val entries = mutableListOf<Pair<String, ByteArray>>()
        val settingsPrefs = context.getSharedPreferences(PREFS_NAME_SETTINGS, Context.MODE_PRIVATE)
        entries += (META_PREFIX + "settings.json") to
            stripDeviceState(prefsToJson(settingsPrefs)).toByteArray(Charsets.UTF_8)
        return entries
    }
}
