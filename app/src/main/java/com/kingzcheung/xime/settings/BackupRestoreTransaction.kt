package com.kingzcheung.xime.settings

import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

internal interface BackupPreferenceStore {
    fun validate(json: ByteArray)
    fun snapshot(name: String): ByteArray
    fun restore(name: String, json: ByteArray, replace: Boolean = false, replaceKeyPrefs: Boolean = false)
}

/**
 * 解压备份包的上限（12-13 P0 排查）：以前只限压缩包 256 MiB，解开多大、多少条不管，一个「压缩炸弹」或坏包能把内存、存储撑满，
 * 恢复做到一半进程被杀。条目数、单条、总量、设置 JSON 各有上限，暂存前还要留够空余空间。
 */
internal data class RestoreLimits(
    val maxEntries: Int = 20_000,
    val maxEntryBytes: Long = 256L * 1024 * 1024,
    val maxJsonBytes: Long = 16L * 1024 * 1024,
    val maxTotalBytes: Long = 1024L * 1024 * 1024,
    /** 暂存（和写之前的旧文件副本）之外至少留这么多空余，免得恢复把手机存储写满。 */
    val minFreeBytes: Long = 64L * 1024 * 1024,
)

/** Validate the complete archive, then commit files and preferences with rollback. */
internal object BackupRestoreTransaction {
    /**
     * 已经写进去、还留着写之前那份的恢复。调用方确认恢复后的设置真能用（布局加载、方案部署都成功）再 [discard]；
     * 不能用就 [rollback] 整份退回去（12-13 P0 排查：以前写进去就算完，部署失败坏设置留在机器上）。
     */
    class Receipt internal constructor(private val undo: () -> Unit, private val cleanup: () -> Unit) {
        private var done = false
        @Synchronized fun discard() { if (!done) { done = true; cleanup() } }
        @Synchronized fun rollback(): Result<Unit> {
            if (done) return Result.failure(IllegalStateException("恢复已经确认或退回过"))
            done = true
            return runCatching { undo() }.also { if (it.isSuccess) cleanup() }
        }
    }

    @Synchronized
    fun restore(filesDir: File, preferences: BackupPreferenceStore, bytes: ByteArray,
        limits: RestoreLimits = RestoreLimits(), freeSpace: () -> Long = { filesDir.usableSpace }): Result<Unit> =
        begin(filesDir, preferences, bytes, limits, freeSpace).map { it.discard() }

    private val DISCARD_OUTPUT = object : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    /** 读一条，最多 [limit] 字节；超了直接失败，不先整条读进内存。 */
    private fun java.io.InputStream.copyBounded(out: java.io.OutputStream, limit: Long, what: String, total: LongArray, totalLimit: Long): Long {
        val chunk = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            val read = read(chunk)
            if (read < 0) return copied
            copied += read
            total[0] += read
            require(copied <= limit) { "备份包里的 $what 过大" }
            require(total[0] <= totalLimit) { "备份包解开后过大" }
            out.write(chunk, 0, read)
        }
    }

    @Synchronized
    fun begin(filesDir: File, preferences: BackupPreferenceStore, bytes: ByteArray,
        limits: RestoreLimits = RestoreLimits(), freeSpace: () -> Long = { filesDir.usableSpace }): Result<Receipt> {
        val staging = File(filesDir, ".restore-${UUID.randomUUID()}")
        val changes = mutableListOf<Pair<File, File>>()
        val oldFiles = linkedMapOf<File, File?>()
        val settings = linkedMapOf<String, ByteArray>()
        val oldSettings = linkedMapOf<String, ByteArray>()
        val newerCustomTargets = hashSetOf<File>()
        var preserveRecovery = false
        var handedOver = false
        fun target(base: File, relative: String): File {
            require(relative.isNotBlank() && !relative.startsWith("/") && !relative.contains('\\') &&
                !Regex("^[A-Za-z]:").containsMatchIn(relative) && relative.split('/').none { it == ".." }) {
                "备份包包含非法路径: $relative"
            }
            val file = File(base, relative).canonicalFile
            require(file.path.startsWith(base.canonicalPath + File.separator)) { "备份包路径越界: $relative" }
            return file
        }
        try {
            check(staging.mkdirs()) { "无法创建恢复暂存目录" }
            var count = 0
            var entries = 0
            val unpacked = LongArray(1)
            fun readJson(input: java.io.InputStream, what: String): ByteArray =
                java.io.ByteArrayOutputStream().also { input.copyBounded(it, limits.maxJsonBytes, what, unpacked, limits.maxTotalBytes) }.toByteArray()
            var keySettingsSnapshot = 0
            val seen = hashSetOf<String>()
            ZipInputStream(bytes.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    require(++entries <= limits.maxEntries) { "备份包条目过多" }
                    if (entry.isDirectory) { input.closeEntry(); continue }
                    // 以后的版本写的备份包用新前缀，当成这一版的
                    val name = BackupManager.incomingEntry(entry.name)
                    require(seen.add(name)) { "备份包包含重复条目: $name" }
                    val rel = name.removePrefix(BackupManager.META_PREFIX)
                    val metadata = name.startsWith(BackupManager.META_PREFIX)
                    val prefsName = when {
                        metadata && rel == "settings.json" -> BackupManager.PREFS_NAME_SETTINGS
                        metadata && rel.startsWith("plugin_configs/") && rel.endsWith(".json") -> {
                            val id = rel.removePrefix("plugin_configs/").removeSuffix(".json")
                            require(id.isNotBlank() && !id.contains('/') && !id.contains('\\') && id != "..") {
                                "插件配置标识无效"
                            }
                            "plugin_cfg_$id"
                        }
                        metadata && rel.startsWith("prefs/") && rel.endsWith(".json") ->
                            rel.removePrefix("prefs/").removeSuffix(".json")
                                .takeIf { it in BackupManager.SETTINGS_PREFS || it in BackupManager.PARTIAL_PREFS }
                        else -> null
                    }
                    if (prefsName != null) {
                        val data = readJson(input, rel)
                        preferences.validate(data)
                        // 主设置的值里以后的版本换了名字的，换回这一版的
                        settings[prefsName] = if (metadata && rel == "settings.json") NewerBackupNames.incomingSettings(data) else data
                    } else if (metadata && rel == "manifest.json") {
                        val manifestObj = org.json.JSONObject(readJson(input, rel).toString(Charsets.UTF_8))
                        if (manifestObj.has("keySettingsSnapshot")) {
                            val rawSnap = manifestObj.get("keySettingsSnapshot")
                            require(rawSnap is Int && rawSnap >= 0) { "备份清单中的按键快照版本无效" }
                            keySettingsSnapshot = rawSnap
                        }
                    } else {
                        // 以后的版本写的键盘配置文件（新文件名）落到这一版的名字上
                        val newerCustom = !metadata && name == NewerBackupNames.KEYBOARD_CUSTOM_FILE
                        val filesRelPath = if (metadata && rel.startsWith("files/")) rel.removePrefix("files/") else null
                        val destination = when {
                            !metadata -> target(File(filesDir, "rime"), if (newerCustom) KeysConfigHelper.XIME_CUSTOM_CONFIG_FILE else name)
                            rel == "plugins.xml" -> File(filesDir, "plugins.xml")
                            rel.startsWith("plugins/") -> target(File(filesDir, "plugins"), rel.removePrefix("plugins/"))
                            filesRelPath != null -> filesRelPath.let { path ->
                                require(BackupManager.isFilesEntry(path, personal = true)) { "备份包包含未知文件: $path" }
                                target(filesDir, path)
                            }
                            rel.startsWith("cells/") -> rel.removePrefix("cells/").let { file ->
                                require(BackupManager.isCellEntry(file)) { "备份包包含未知文件: $file" }
                                target(File(filesDir, BackupManager.CELLS_DIR), file)
                            }
                            rel.startsWith("cell_extras/") -> rel.removePrefix("cell_extras/").let { file ->
                                require(BackupManager.isCellExtraEntry(file)) { "备份包包含未知文件: $file" }
                                target(File(filesDir, BackupManager.CELLS_DIR), file)
                            }
                            rel.startsWith("key_sounds/") -> rel.removePrefix("key_sounds/").let { file ->
                                require(com.kingzcheung.xime.service.CustomKeySounds.isBackupEntry(file)) { "备份包包含未知文件: $file" }
                                target(com.kingzcheung.xime.service.CustomKeySounds.dir(filesDir), file)
                            }
                            else -> null
                        }
                        if (destination != null) {
                            val clash = changes.indexOfFirst { it.first == destination }
                            // 键盘配置新旧两个名字都在：这一版读的是自己名字的那个，留它，新名字的那个不收。
                            require(clash < 0 || newerCustom || destination in newerCustomTargets) { "备份包目标重复" }
                            if (clash < 0 || !newerCustom) {
                                if (clash >= 0) changes.removeAt(clash)
                                if (newerCustom) newerCustomTargets += destination
                                val staged = File(staging, "new-$count")
                                require(freeSpace() > limits.minFreeBytes) { "存储空间不足，无法恢复备份" }
                                staged.outputStream().use { input.copyBounded(it, limits.maxEntryBytes, name, unpacked, limits.maxTotalBytes) }
                                when (filesRelPath) {
                                    "custom-keyboard-layouts.json" -> CustomKeyboardLayouts.parseJson(staged.readText())
                                    DoublePinyinSchemes.FILE -> DoublePinyinSchemes.validateArchiveJson(staged.readText())
                                }
                                if (metadata && rel.startsWith("key_sounds/")) {
                                    com.kingzcheung.xime.service.CustomKeySounds.validateBackupFile(
                                        rel.removePrefix("key_sounds/"),
                                        staged,
                                    )
                                }
                                changes += destination to staged
                            }
                        } else {
                            // 跳过不直接落盘的元数据条目（如剪贴板/打字统计）也要计入总解压字节上限，防止超限绕过。
                            input.copyBounded(DISCARD_OUTPUT, limits.maxEntryBytes, name, unpacked, limits.maxTotalBytes)
                        }
                    }
                    count++
                    input.closeEntry()
                }
            }
            require(count > 0) { "备份包为空" }
            val replaceKeySettings = keySettingsSnapshot == KeySettingsBackup.SNAPSHOT_VERSION
            if (replaceKeySettings) {
                val mainSettings = settings[BackupManager.PREFS_NAME_SETTINGS]
                    ?: error("备份包标记了按键快照，但缺少主设置")
                KeySettingsBackup.validateOwnedInPrefsJson(mainSettings, requireCanonical = true)
            }
            settings.keys.forEach { oldSettings[it] = preferences.snapshot(it) }
            require(freeSpace() - changes.sumOf { it.first.takeIf(File::isFile)?.length() ?: 0L } > limits.minFreeBytes) {
                "存储空间不足，无法恢复备份"
            }
            changes.forEachIndexed { index, (destination, _) ->
                require(!destination.exists() || destination.isFile) { "恢复目标不是文件: ${destination.name}" }
                oldFiles[destination] = if (destination.exists()) File(staging, "old-$index").also {
                    destination.copyTo(it)
                } else null
            }
            // 备份里带了的用户词库（leveldb 目录）整个换成备份里的：本机多出来的 .log/.ldb/MANIFEST 不删的话，
            // leveldb 打开时会把多出来的 .log 重放回去，恢复后的词库又带上备份之后学的词（11-04 平板实测）。
            val rimeDir = File(filesDir, "rime").canonicalFile
            val restored = changes.map { it.first }.toSet()
            val strays = changes.map { it.first.parentFile }
                .filter { it.name.endsWith(".userdb") && it.parentFile?.canonicalFile == rimeDir }
                .distinct()
                .flatMap { dir -> dir.listFiles().orEmpty().filter { it.isFile && it !in restored && it.name !in LEVELDB_RUNTIME } }
            val removed = strays.mapIndexed { index, file -> file to File(staging, "stray-$index").also { file.copyTo(it) } }
            /** 退回写之前：文件、多出来被删的词库碎片、设置。退回本身出错的都挂在 [failure] 上，并保留暂存目录供手动救回。 */
            fun undoInto(failure: Exception) {
                oldFiles.entries.toList().asReversed().forEach { (destination, old) ->
                    try {
                        if (old == null) { if (destination.isFile) check(destination.delete()) }
                        else old.copyTo(destination, overwrite = true)
                    } catch (rollback: Exception) { failure.addSuppressed(rollback); preserveRecovery = true }
                }
                removed.forEach { (file, copy) ->
                    try { if (!file.exists()) copy.copyTo(file) }
                    catch (rollback: Exception) { failure.addSuppressed(rollback); preserveRecovery = true }
                }
                oldSettings.forEach { (name, data) ->
                    try { preferences.restore(name, data, replace = true) }
                    catch (rollback: Exception) { failure.addSuppressed(rollback); preserveRecovery = true }
                }
            }
            try {
                changes.forEach { (destination, staged) ->
                    check(destination.parentFile.isDirectory || destination.parentFile.mkdirs()) { "无法创建恢复目录" }
                    staged.copyTo(destination, overwrite = true)
                }
                strays.forEach { check(!it.exists() || it.delete()) { "无法清理旧词库文件: ${it.name}" } }
                settings.forEach { (name, data) ->
                    preferences.restore(
                        name,
                        data,
                        replaceKeyPrefs = replaceKeySettings && name == BackupManager.PREFS_NAME_SETTINGS,
                    )
                }
            } catch (failure: Exception) {
                undoInto(failure)
                throw failure
            }
            // 写成功了：暂存目录（含写之前的副本）交给回执，调用方确认能用才删。
            handedOver = true
            return Result.success(Receipt(
                undo = {
                    val failure = IllegalStateException("退回恢复前的设置时出错")
                    undoInto(failure)
                    if (failure.suppressed.isNotEmpty()) throw failure
                },
                cleanup = { if (!preserveRecovery) staging.deleteRecursively() },
            ))
        } catch (failure: Exception) {
            return Result.failure(failure)
        } finally {
            // Only this transaction's unique, app-private directory may be deleted.
            if (!handedOver && !preserveRecovery) staging.deleteRecursively()
        }
    }

    /** leveldb 的锁和运行日志不是数据，备份里也不带（见 [BackupManager.isRimePersonalFile]），留着不动。 */
    private val LEVELDB_RUNTIME = setOf("LOCK", "LOG", "LOG.old")
}
