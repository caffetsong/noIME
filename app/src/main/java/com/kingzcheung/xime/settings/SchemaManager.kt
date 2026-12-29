package com.kingzcheung.xime.settings

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import com.kingzcheung.xime.util.FileLogger
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlScalar
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile

data class SchemaMeta(
    val schemaId: String,
    val name: String,
    val version: String = "",
    val author: String = "",
    val description: String = "",
    val language: InputLanguage = InputProfiles.builtin(schemaId).language,
    val scheme: InputScheme = InputProfiles.builtin(schemaId).scheme,
    /** 方案没写 `language:`、CyIME 也不认识：可以由用户在设置里选语言（[SchemaLanguageChoice]）。 */
    val languageAssignable: Boolean = false,
    /** [language] 是用户选的，不是方案写的。 */
    val languageChosen: Boolean = false,
    /** 仅 CyIME 生成的方案可以按「原方案 × 自建布局」处理，不能靠用户文件名猜。 */
    val generatedLayout: Boolean = false,
    /** schema.dependencies 中声明的依赖方案 ID（用于详情页展示与关联文件跳转）。 */
    val dependencies: List<String> = emptyList(),
) {
    fun toSchemaInfo() = SchemaInfo(schemaId, name, version, author, description,
        isDownloaded = true, language = language, scheme = scheme)
}

/**
 * 方案中 `switches` 定义的一个开关项。
 * - [name] 非空时表示布尔开关（如 ascii_mode / full_shape / ascii_punct）。
 * - [options] 非空时表示多选一开关（如简繁切换，同一时刻只有一个 option 为 true）。
 * - [abbrev] 自定义缩写（可能每个状态一个），供菜单栏展示用；为空时取 states 首字符。
 * - [reset] 方案写的默认状态（states 的序号）；没写时为 null。
 */
data class SchemaSwitch(
    val name: String = "",
    val options: List<String> = emptyList(),
    val states: List<String> = emptyList(),
    val abbrev: List<String> = emptyList(),
    val reset: Int? = null,
)

/** 标点宽度/样式相关的方案选项名：full_shape / half_shape / ascii_punct 是同一件事的三种写法。 */
internal val PUNCTUATION_WIDTH_SWITCH_NAMES = setOf("full_shape", "half_shape", "ascii_punct")

/**
 * 该方案开关是否属于「标点宽度」。
 *
 * 界面只保留统一的「全角／半角」入口（见 [com.kingzcheung.xime.service.ImeSessionController]），
 * 方案里的 full_shape / half_shape / ascii_punct（含 options 选项组形式，如
 * `options: [full_shape, half_shape]`）都不再作为独立菜单项重复展示。
 */
internal fun isPunctuationWidthSwitch(switch: SchemaSwitch): Boolean =
    switch.name in PUNCTUATION_WIDTH_SWITCH_NAMES ||
        switch.options.any { it in PUNCTUATION_WIDTH_SWITCH_NAMES }

@Serializable
internal data class SchemaYaml(val schema: SchemaEntry)

@Serializable
internal data class SchemaEntry(
    @SerialName("schema_id") val schemaId: String = "",
    val name: String = "",
    val version: String = "",
    val description: String? = null,
    val language: String? = null,
    @SerialName("input_scheme") val inputScheme: String? = null,
)

object SchemaManager {
    private const val TAG = "SchemaManager"
    private val enabledChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val enabledSchemasChanged = enabledChanges.asSharedFlow()
    internal const val ASSET_INSTALL_MARKER = ".cyime-assets-installing"
    private const val CUSTOM_YAML = "default.custom.yaml"
    internal val yaml = Yaml(configuration = YamlConfiguration(strictMode = false, anchorsAndAliases = com.charleskorn.kaml.AnchorsAndAliases.Permitted(maxAliasCount = UInt.MAX_VALUE)))

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getRimeDir(context: Context): File =
        File(context.filesDir, "rime")

    /** market 根目录（与 rime/ 同级，不属于 Rime 数据）。 */
    fun getMarketDir(context: Context): File =
        File(context.filesDir, "market")

    /** 每个方案在 market 下的独立子目录：market/{schemeId}/ */
    fun getMarketDir(context: Context, schemeId: String): File =
        File(getMarketDir(context), schemeId)

    /** 检查方案的压缩包是否已下载（market/{schemeId}/ 存在且包含文件）。 */
    fun isSchemeDownloaded(context: Context, schemeId: String): Boolean {
        val dir = getMarketDir(context, schemeId)
        return dir.exists() && (dir.listFiles()?.any { it.isFile } == true)
    }

    /** 删除 market 中指定方案的整个子目录（含压缩包），并清理本地版本记录。 */
    fun deleteSchemeArchive(context: Context, schemeId: String): Boolean {
        val dir = getMarketDir(context, schemeId)
        val removed = if (!dir.exists()) false else dir.deleteRecursively()
        if (removed) {
            MarketVersionStore.removeSchemeVersion(context, schemeId)
        }
        return removed
    }

    /**
     * 列出 market/{schemeId}/ 下归档文件解压后将会放置到 rime/ 的所有文件名。
     * 用于安装前的文件冲突提示。
     */
    suspend fun listInstallTargetFiles(context: Context, schemeId: String): List<String> {
        val dir = getMarketDir(context, schemeId)
        if (!dir.exists()) return emptyList()
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.flatMap { listArchiveTargetFiles(it) }
    }

    /**
     * 计算市场包中每个目标文件的 sha256（用于冲突检测）。
     * 与 [listInstallTargetFiles] 对应，返回值是相同结构的目标文件名 → sha256。
     */
    suspend fun computeTargetSha256Map(context: Context, schemeId: String): Map<String, String> = withContext(Dispatchers.IO) {
        val dir = getMarketDir(context, schemeId)
        if (!dir.exists()) return@withContext emptyMap()
        val files = dir.listFiles()?.filter { it.isFile } ?: return@withContext emptyMap()
        val result = mutableMapOf<String, String>()

        for (file in files) {
            when {
                file.name.endsWith(".zip", ignoreCase = true) -> {
                    val entryNames = mutableListOf<String>()
                    ZipFile(file).use { zip ->
                        zip.entries().asSequence().forEach { entry ->
                            if (!entry.isDirectory && !isAppleDouble(entry.name)) {
                                entryNames.add(entry.name)
                            }
                        }
                    }
                    val baseDir = findSchemaBaseDir(entryNames)
                    ZipFile(file).use { zip ->
                        zip.entries().asSequence().forEach { entry ->
                            val originalName = entry.name
                            if (entry.isDirectory || isAppleDouble(originalName)) return@forEach
                            val name = archiveTarget(originalName, baseDir) ?: return@forEach
                            if (isProtectedImportName(name)) return@forEach
                            val hash = zip.getInputStream(entry).use { streamSha256(it) }
                            result[name] = hash
                        }
                    }
                }

                file.name.endsWith(".tar.gz", ignoreCase = true) || file.name.endsWith(".tgz", ignoreCase = true) -> {
                    val entryNames = mutableListOf<String>()
                    file.inputStream().buffered().use { input ->
                        TarArchiveInputStream(GzipCompressorInputStream(input)).use { tarIn ->
                            var entry = tarIn.nextEntry
                            while (entry != null) {
                                if (!entry.isDirectory && !isAppleDouble(entry.name)) {
                                    entryNames.add(entry.name)
                                }
                                entry = tarIn.nextEntry
                            }
                        }
                    }
                    val baseDir = findSchemaBaseDir(entryNames)
                    file.inputStream().buffered().use { input ->
                        TarArchiveInputStream(GzipCompressorInputStream(input)).use { tarIn ->
                            var entry = tarIn.nextEntry
                            while (entry != null) {
                                val originalName = entry.name
                                if (entry.isDirectory || isAppleDouble(originalName)) {
                                    entry = tarIn.nextEntry
                                    continue
                                }
                                val name = archiveTarget(originalName, baseDir)
                                if (name == null || isProtectedImportName(name)) {
                                    entry = tarIn.nextEntry
                                    continue
                                }
                                val hash = streamSha256(tarIn)
                                result[name] = hash
                                entry = tarIn.nextEntry
                            }
                        }
                    }
                }

                else -> {
                    if (!isProtectedImportName(file.name)) {
                        val hash = fileSha256(file)
                        if (hash != null) result[file.name] = hash
                    }
                }
            }
        }
        result
    }

    data class InstallFromDirResult(
        val success: Boolean,
        val conflicts: List<FileConflictInfo> = emptyList(),
        val newSchemaIds: List<String> = emptyList(),
        val unresolvedDeps: List<String> = emptyList(),
        val failureReason: String? = null,
        val parseFailures: List<String> = emptyList(),
        val resourcesOnly: Boolean = false,
        /** 包里有、但因为是已有的个人配置而保留原文件没覆盖的文件，要告诉用户。 */
        val keptExistingFiles: List<String> = emptyList(),
        val canInstallWithoutUserConfig: Boolean = false,
        /** 装上了、但要告诉用户的事（包自带的标点表为什么没用上等），每条一行。 */
        val notes: List<String> = emptyList(),
        /** 包里装上的语法模型文件名。 */
        val grammarModels: List<String> = emptyList(),
    )

    /**
     * 从 market/{packageId}/ 执行统一安装：冲突检测 → 解压 → 清单创建。
     * 所有导入路径（市场/文件/URL）最终都汇聚于此。
     */
    suspend fun installPackageFromMarketDir(
        context: Context,
        packageId: String,
        displayName: String,
        version: String = "",
        fromMarket: Boolean = false,
        dependencies: List<String> = emptyList(),
        resolveDepUrl: (String) -> String? = { null },
        switchEnabled: Boolean = true,
        replaceConflictingFiles: Boolean = false,
        overwriteUserConfig: Boolean = !fromMarket,
    ): InstallFromDirResult = withContext(Dispatchers.IO) {
      SchemaManifestManager.packageMutex.withLock {
        val staged = File(context.cacheDir, "schema-install-${java.util.UUID.randomUUID()}")
        try {
            val dir = getMarketDir(context, packageId)
            if (!dir.exists() || dir.listFiles()?.none { it.isFile } != false) {
                FileLogger.w(TAG, "installPackageFromMarketDir: dir not found or empty: $dir")
                return@withContext InstallFromDirResult(success = false, failureReason = "压缩包不存在")
            }

            val targetFiles = listInstallTargetFiles(context, packageId)
            if (targetFiles.isEmpty()) {
                FileLogger.w(TAG, "installPackageFromMarketDir: no target files in $packageId")
                return@withContext InstallFromDirResult(success = false, failureReason = "归档中没有文件")
            }
            FileLogger.i(TAG, "installPackageFromMarketDir: found ${targetFiles.size} target files for $packageId")

            val sha256Map = computeTargetSha256Map(context, packageId)
            FileLogger.i(TAG, "installPackageFromMarketDir: computed sha256 for ${sha256Map.size} files")

            // 同一个方案已经由别的包给了不同的标点表：和同名文件一起让用户确认，不静默换（PackageDefaults.conflicts）。
            val punctuationConflicts = if (packageId == SchemaManifestManager.BUILTIN_PACKAGE_ID) emptyList() else runCatching {
                PackageDefaults.conflicts(context, getRimeDir(context), packageId, readArchiveDefaults(context, packageId),
                    targetFiles.filter { '/' !in it && it.endsWith(".schema.yaml") }.map { it.removeSuffix(".schema.yaml") })
            }.getOrDefault(emptyList())
            val conflicts = SchemaManifestManager.detectConflicts(
                context, packageId, targetFiles, sha256Map,
                overwriteUserConfig = overwriteUserConfig,
            ) + punctuationConflicts
            if (conflicts.isNotEmpty() && !replaceConflictingFiles) {
                val hasNonUserConfig = targetFiles.any {
                    !SchemaManifestManager.isProtectedSystemFile(it) && !SchemaManifestManager.isImportableUserConfig(it)
                }
                FileLogger.w(TAG, "installPackageFromMarketDir: conflicts detected: ${conflicts.map { "${it.fileName} (${it.claimedBy})" }}")
                return@withContext InstallFromDirResult(
                    success = false,
                    conflicts = conflicts,
                    canInstallWithoutUserConfig = hasNonUserConfig && conflicts.any {
                        SchemaManifestManager.isImportableUserConfig(it.fileName)
                    },
                )
            }

            val before = discoverSchemas(context).map { it.schemaId }.toSet()
            FileLogger.i(TAG, "installPackageFromMarketDir: schemas before install: $before")

            var declaredOrder = emptyList<String>()
            var packagePunctuation: String? = null
            var packagePunctuationNote: String? = null
            val ok = installFromMarketToRime(context, packageId, staged) { defaults ->
                topLevelSection(defaults, "schema_list")?.let { section ->
                    declaredOrder = runCatching { readEnabledSchemaList(section) }.getOrNull().orEmpty()
                }
                // 包里的 default.yaml 不覆盖 CyIME 的；只抽出它的标点表，包里方案的标点从它读（PackageDefaults）。
                // CyIME 自己的内置方案集（builtin）就该用 CyIME 的标点，不另存。
                if (packageId != SchemaManifestManager.BUILTIN_PACKAGE_ID) {
                    packagePunctuation = runCatching { PackageDefaults.extract(defaults) }.getOrNull()
                    packagePunctuationNote = runCatching { PackageDefaults.rejectReason(defaults) }.getOrNull()
                        ?.let(PackageDefaults::rejectNote)
                }
            }
            if (!ok) {
                FileLogger.e(TAG, "installPackageFromMarketDir: installFromMarketToRime returned false")
                return@withContext InstallFromDirResult(success = false, failureReason = "安装失败")
            }

            // 电脑上存成 GBK、Big5、UTF-16 的方案和词库，Rime 读出来全是乱码：装之前转成 UTF-8（ImportedTextEncoding）。
            // 内置方案集都是 UTF-8，词库又大，不看。
            val encodingNotes: List<Pair<String, String>> = if (packageId == SchemaManifestManager.BUILTIN_PACKAGE_ID) emptyList() else
                targetFiles.filter(ImportedTextEncoding::isText).mapNotNull { name ->
                    val file = File(staged, name)
                    if (!file.isFile || !file.canonicalPath.startsWith(staged.canonicalPath + File.separator)) return@mapNotNull null
                    runCatching { ImportedTextEncoding.note(name, ImportedTextEncoding.fixInPlace(file)) }
                        .onFailure { FileLogger.w(TAG, "installPackageFromMarketDir: encoding check skipped for $name: ${it.message}") }
                        .getOrNull()?.let { name to it }
                }

            // Rime 装载根目录下以 schema_id 命名的方案；目录名和文件名不是方案 ID。
            val definitions = targetFiles.filter { it.endsWith(".schema.yaml") }
            val rootDefinitions = definitions.filterNot { '/' in it || '\\' in it }
            if (definitions.isNotEmpty() && rootDefinitions.isEmpty()) {
                return@withContext InstallFromDirResult(false, failureReason =
                    "方案文件分散在子目录中，请把要用的 .schema.yaml 和配套词库按 Rime 用户目录结构打成一个包")
            }
            val targetSchemaIds = linkedSetOf<String>()
            val parseFailures = mutableListOf<String>()
            val unreadableFiles = mutableListOf<String>()
            for (name in rootDefinitions) {
                val meta = parseSchemaYaml(File(staged, name))
                val issue = when {
                    meta == null -> "$name 无法读取 schema/schema_id"
                    name != "${meta.schemaId}.schema.yaml" ->
                        "$name 应命名为 ${meta.schemaId}.schema.yaml"
                    else -> null
                }
                if (issue != null) {
                    parseFailures.add(issue)
                    unreadableFiles.add(name)
                } else {
                    targetSchemaIds.add(name.removeSuffix(".schema.yaml"))
                }
            }
            if (unreadableFiles.isNotEmpty() && (targetSchemaIds.isEmpty() ||
                    unreadableFiles.any { File(getRimeDir(context), it).exists() })) {
                return@withContext InstallFromDirResult(false, failureReason = parseFailures.joinToString("\n"))
            }
            val punctuationFile = packagePunctuation?.let { text ->
                PackageDefaults.fileName(packageId).also { File(staged, it).writeText(text) }
            }
            // 包里的语法模型没下完、不是模型：不装，原来那份照用（和单独导入一样）。
            val badGrammars = targetFiles.filter { GrammarModelFile.isGrammar(it) }
                .mapNotNull { name -> File(staged, name).takeIf { it.isFile }?.let(GrammarModelFile::problem)?.let { name to it } }.toMap()
            if (badGrammars.isNotEmpty() && targetFiles.all { it in badGrammars })
                return@withContext InstallFromDirResult(false, failureReason =
                    badGrammars.entries.joinToString("\n") { (name, why) -> "「$name」没有导入：$why" })
            val installTargets = targetFiles - unreadableFiles.toSet() - badGrammars.keys + listOfNotNull(punctuationFile)
            var listedBefore: Boolean? = null
            var enabledBefore: List<String>? = null
            var frontendChanged = false
            try {
              SchemaManifestManager.installStagedFiles(
                context, packageId, displayName, version, fromMarket, staged, installTargets,
                overwriteUserConfig = overwriteUserConfig,
              ) { installedFiles ->
                frontendChanged = installedFiles.any { it == "xime.custom.yaml" || it.startsWith("themes/") }
                // 导入包更新了前端键盘/皮肤配置或背景图：立刻刷新内存配置，不必等重启输入法才生效（#1122）。
                if (frontendChanged) reloadFrontendConfig(context)
                val keptExisting = installTargets.distinct().filter { name ->
                    name !in installedFiles && !SchemaManifestManager.isProtectedSystemFile(name) &&
                        File(staged, name).isFile && File(getRimeDir(context), name).exists()
                }
                if (keptExisting.isNotEmpty()) FileLogger.i(TAG, "installPackageFromMarketDir: kept existing $keptExisting")

                val after = discoverSchemas(context).map { it.schemaId }.toSet()
                val newIds = (after - before).toList()
                FileLogger.i(TAG, "installPackageFromMarketDir: schemas after install: $after, new: $newIds")

                var unresolved = emptyList<String>()
                var dependencyIds = emptyList<String>()
                if (dependencies.isNotEmpty()) {
                    val completion = RimeDependencyResolver.complete(
                        context = context,
                        schemaId = newIds.firstOrNull() ?: packageId,
                        dependencies = dependencies,
                        resolveUrl = resolveDepUrl,
                    )
                    unresolved = (completion.unresolved + completion.failedToDownload + completion.stillMissingFiles).distinct()
                    dependencyIds = completion.downloaded
                } else if (!fromMarket) {
                    unresolved = targetSchemaIds.flatMap { RimeDependencyResolver.missingImportFiles(getRimeDir(context), getBuildDir(context), it) }.distinct()
                }

                SchemaManifestManager.appendDependencies(context, packageId, dependencyIds)

                if (fromMarket) {
                    listedBefore = packageId in SettingsPreferences.getInstalledMarketIds(context)
                    SettingsPreferences.addInstalledMarketId(context, packageId)
                }

                // 至少启用一个新方案，避免 RimeEngine 因 schema_list 为空而挂起。
                // 更新已安装方案时（switchEnabled=false）不强制切换启用列表，保留用户现有方案。
                val availableIds = targetSchemaIds.intersect(after)
                val firstSchema = CuratedRimeSchemes.preferredSchema(packageId, availableIds)
                    ?: declaredOrder.firstOrNull { it in availableIds }
                    ?: newIds.firstOrNull { it in availableIds }
                    ?: availableIds.firstOrNull()
                if (firstSchema != null && switchEnabled) {
                    val enabled = getEnabledSchemas(context)
                    enabledBefore = enabled
                    setEnabledSchemas(context, (enabled + firstSchema).distinct())
                    LanguagePreferences.enableForSchema(context, firstSchema)
                }

                // 包的标点补丁跟着新装的方案写好（没变不写），接下来的部署就带上。
                runCatching { PackageDefaults.sync(context) }
                    .onFailure { FileLogger.e(TAG, "installPackageFromMarketDir: package punctuation failed", it) }
                FileLogger.i(TAG, "installPackageFromMarketDir: success for $packageId, firstSchema=$firstSchema")
                InstallFromDirResult(success = true, newSchemaIds = newIds, unresolvedDeps = unresolved,
                    parseFailures = parseFailures, resourcesOnly = definitions.isEmpty(), keptExistingFiles = keptExisting,
                    notes = listOfNotNull(packagePunctuationNote) + badGrammars.map { (name, why) -> "「$name」没有导入：$why" } +
                        encodingNotes.filter { it.first in installedFiles }.map { it.second },
                    grammarModels = installedFiles.filter { '/' !in it && GrammarModelFile.isGrammar(it) })
              }
            } catch (e: Exception) {
                // 文件和清单已经退回（installStagedFiles）；这里退登记、启用的方案和内存里的键盘配置。
                if (listedBefore == false) runCatching { SettingsPreferences.removeInstalledMarketId(context, packageId) }
                enabledBefore?.let { before -> runCatching { setEnabledSchemas(context, before) } }
                if (frontendChanged) reloadFrontendConfig(context)
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "installPackageFromMarketDir: UNCAUGHT exception for $packageId", e)
            return@withContext InstallFromDirResult(success = false, failureReason = "安装异常: ${e.message}")
        } finally {
            staged.deleteRecursively()
        }
      }
    }

    private fun reloadFrontendConfig(context: Context) {
        runCatching {
            KeysConfigHelper.loadConfig(context)
            com.kingzcheung.xime.ui.theme.KeyboardThemes.reload(context)
        }.onFailure { FileLogger.w(TAG, "installPackageFromMarketDir: frontend config reload skipped: ${it.message}") }
    }

    /**
     * 存着的方案包（market/<包>/ 下的压缩包）里那份 default.yaml 的内容；没有、太大（超过 256 KB，同导入时）、读不出时 null。
     * 不解压整个包，只读这一个条目：导入前查标点表冲突、方案管理页查老包能不能用上自带标点（[PackageDefaults]）。
     */
    internal fun readArchiveDefaults(context: Context, packageId: String): String? {
        val files = getMarketDir(context, packageId).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: return null
        for (archive in files) {
            val text = runCatching { readDefaultsEntry(archive) }.getOrNull()
            if (text != null) return text
        }
        return null
    }

    private fun readDefaultsEntry(archive: File): String? {
        val limit = 1L..262144L
        return when {
            archive.name.endsWith(".zip", ignoreCase = true) -> ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory && !isAppleDouble(it.name) }.toList()
                val baseDir = findSchemaBaseDir(entries.map { it.name })
                val entry = entries.firstOrNull { archiveTarget(it.name, baseDir) == "default.yaml" && it.size in limit }
                    ?: return null
                zip.getInputStream(entry).bufferedReader().use { it.readText() }
            }
            archive.name.endsWith(".tar.gz", ignoreCase = true) || archive.name.endsWith(".tgz", ignoreCase = true) -> {
                val all = mutableListOf<String>()
                TarArchiveInputStream(GzipCompressorInputStream(archive.inputStream().buffered())).use { tar ->
                    var e = tar.nextEntry
                    while (e != null) { if (!e.isDirectory && !isAppleDouble(e.name)) all += e.name; e = tar.nextEntry }
                }
                val baseDir = findSchemaBaseDir(all)
                TarArchiveInputStream(GzipCompressorInputStream(archive.inputStream().buffered())).use { tar ->
                    var e = tar.nextEntry
                    while (e != null) {
                        if (!e.isDirectory && archiveTarget(e.name, baseDir) == "default.yaml" && e.size in limit)
                            return tar.bufferedReader().readText()
                        e = tar.nextEntry
                    }
                }
                null
            }
            else -> null
        }
    }

    /** 解析单个归档（或普通文件）将被释放到 rime/ 的目标文件名列表。 */
    private fun listArchiveTargetFiles(archiveFile: File): List<String> {
        val entryNames = when {
            archiveFile.name.endsWith(".zip", ignoreCase = true) -> {
                val names = mutableListOf<String>()
                ZipFile(archiveFile).use { zip ->
                    zip.entries().asSequence().forEach { entry ->
                        if (!entry.isDirectory && !isAppleDouble(entry.name)) names.add(entry.name)
                    }
                }
                names
            }
            archiveFile.name.endsWith(".tar.gz", ignoreCase = true) || archiveFile.name.endsWith(".tgz", ignoreCase = true) -> {
                val names = mutableListOf<String>()
                TarArchiveInputStream(GzipCompressorInputStream(archiveFile.inputStream().buffered())).use { tar ->
                    var entry = tar.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && !isAppleDouble(entry.name)) names.add(entry.name)
                        entry = tar.nextEntry
                    }
                }
                names
            }
            else -> return listOf(archiveFile.name)
        }
        if (entryNames.isEmpty()) return emptyList()
        val baseDir = findSchemaBaseDir(entryNames)
        return entryNames.mapNotNull { archiveTarget(it, baseDir) }
            .filterNot { isProtectedImportName(it) }
    }

    /**
     * 从 market 目录安装方案到 rime 目录：
     * - .zip / .tar.gz / .tgz → 解压
     * - 其他文件 → 直接复制
     */
    /**
     * 从 market/{schemeId}/ 安装所有已下载文件到 rime 目录：
     * - .zip / .tar.gz / .tgz → 解压
     * - 其他文件 → 直接复制
     */
    fun installFromMarketToRime(context: Context, schemeId: String, destination: File = getRimeDir(context),
                                onPackageDefaults: ((String) -> Unit)? = null): Boolean {
        val dir = getMarketDir(context, schemeId)
        if (!dir.exists()) return false
        val files = dir.listFiles()?.filter { it.isFile } ?: return false
        if (files.isEmpty()) return false
        val rimeDir = destination
        if (!rimeDir.exists()) rimeDir.mkdirs()
        var allOk = true
        for (file in files) {
            try {
                val name = file.name
                // 解压前先校验压缩包完整性
                val isArchive = name.endsWith(".zip", ignoreCase = true) ||
                    name.endsWith(".tar.gz", ignoreCase = true) || name.endsWith(".tgz", ignoreCase = true)
                if (isArchive && !validateArchive(file)) {
                    FileLogger.e(TAG, "installFromMarketToRime: ${file.name} is corrupted for $schemeId, deleting")
                    file.delete()
                    allOk = false
                    continue
                }
                val ok = when {
                    name.endsWith(".zip", ignoreCase = true) -> importZipFromFile(file, rimeDir, onPackageDefaults)
                    name.endsWith(".tar.gz", ignoreCase = true) || name.endsWith(".tgz", ignoreCase = true) ->
                        importTarGzFromFile(file, rimeDir, onPackageDefaults)
                    else -> {
                        val target = File(rimeDir, file.name)
                        file.copyTo(target, overwrite = true)
                        FileLogger.i(TAG, "Copied ${file.name} to rime dir")
                        true
                    }
                }
                if (!ok) {
                    FileLogger.e(TAG, "installFromMarketToRime: failed to process ${file.name} for $schemeId, deleting")
                    file.delete()
                    allOk = false
                }
            } catch (e: Exception) {
                FileLogger.e(TAG, "installFromMarketToRime: error processing ${file.name} for $schemeId, deleting", e)
                file.delete()
                allOk = false
            }
        }
        return allOk
    }

    /** 正在用的编译结果，只读；要删要改用 [com.kingzcheung.xime.rime.RimePaths.candidateBuild]。 */
    internal fun getBuildDir(context: Context): File =
        com.kingzcheung.xime.rime.RimePaths.activeBuild(context)

    private fun getCustomYamlFile(context: Context): File =
        File(getRimeDir(context), CUSTOM_YAML)

    fun isSchemaCompiled(context: Context, schemaId: String): Boolean {
        val buildDir = getBuildDir(context)
        return File(buildDir, "$schemaId.prism.bin").exists() ||
               File(buildDir, "$schemaId.schema.yaml").exists()
    }

    // F1: 把启用方案直接写进 default.yaml 的 schema_list（纯函数，可单测）
    fun replaceSchemaListBlock(defaultYamlText: String, enabled: List<String>): String {
        if (enabled.isEmpty()) return defaultYamlText
        // 保留原文件换行风格（CRLF/LF），避免把整文件换行符规范化
        val sep = if (defaultYamlText.contains("\r\n")) "\r\n" else "\n"
        val lines = defaultYamlText.lines()
        val headerIdx = lines.indexOfFirst {
            it.trim().substringBefore(':').trim().trim('\"', '\'') == "schema_list" && it.contains(':')
        }

        if (headerIdx < 0) {
            // 同时支持单行 flow-map 的个人补丁。
            val flowPatchIdx = lines.indexOfFirst { it.trim().startsWith("patch:") && it.substringAfter(':').trim().startsWith("{") }
            if (flowPatchIdx >= 0) {
                val value = enabled.joinToString(", ", "[", "]") { "{schema: $it}" }
                val line = lines[flowPatchIdx]
                val existingList = Regex("schema_list\\s*:\\s*\\[[^]]*]")
                val changed = if (existingList.containsMatchIn(line)) existingList.replace(line, "schema_list: $value")
                    else line.replaceFirst("{", "{schema_list: $value, ")
                return lines.toMutableList().apply { this[flowPatchIdx] = changed }.joinToString(sep)
            }
            // default.custom.yaml 的列表必须放在 patch 下，保留原有其它个人补丁。
            val patchIdx = lines.indexOfFirst { it.trim() == "patch:" }
            if (patchIdx >= 0) {
                val inserted = listOf("  schema_list:") + enabled.map { "    - schema: $it" }
                return (lines.take(patchIdx + 1) + inserted + lines.drop(patchIdx + 1)).joinToString(sep)
            }
            // 没有 schema_list 块：在文末追加一个
            val sb = StringBuilder(defaultYamlText)
            if (!defaultYamlText.endsWith("\n")) sb.append(sep)
            sb.append(sep).append("schema_list:").append(sep)
            enabled.forEach { sb.append("  - schema: ").append(it).append(sep) }
            return sb.toString()
        }

        // 吃掉整个 schema_list 块：用户手工改过的文件里，列表项之间或开头可能有注释、空行，
        // 只吃连续的 "-" 行会把注释后面的旧方案留下，停用方案就成了关不掉的。
        // 最后一个列表项之后的空行、注释原样保留，不动别的节。
        val headerIndent = lines[headerIdx].takeWhile { it == ' ' || it == '\t' }
        var scan = headerIdx + 1
        var firstItem = -1
        var lastItem = -1
        while (scan < lines.size) {
            val line = lines[scan]
            val trimmed = line.trim()
            val indent = line.takeWhile { it == ' ' || it == '\t' }
            when {
                trimmed.startsWith("-") -> {
                    if (firstItem < 0) firstItem = scan
                    lastItem = scan
                }
                // 块里的空行、注释；块尾的也先扫过去，下面按 lastItem 决定替换到哪。
                trimmed.isEmpty() || trimmed.startsWith("#") -> Unit
                // 列表项的续行（比 schema_list: 缩进更深）
                indent.length > headerIndent.length -> Unit
                else -> break
            }
            scan++
        }
        // 保留原有列表项的缩进风格（默认比 schema_list: 多两格）
        val listIndent = if (firstItem >= 0) {
            lines[firstItem].takeWhile { it == ' ' || it == '\t' }.ifEmpty { "$headerIndent  " }
        } else "$headerIndent  "

        val rebuilt = buildList {
            add(headerIndent + "schema_list:")
            enabled.forEach { add("$listIndent- schema: $it") }
        }
        val end = if (lastItem >= 0) lastItem + 1 else headerIdx + 1
        return (lines.subList(0, headerIdx) + rebuilt + lines.subList(end, lines.size))
            .joinToString(sep)
    }

    /**
     * F1: 把启用方案写回 `default.yaml` 的 schema_list。
     * librime 编译以 default.yaml 的真实 schema_list 为准（default.custom.yaml 的
     * patch 在本项目构建里不作用到词典编译阶段），所以必须直接改 default.yaml。
     *
     * @param schemaIds 缺省取当前启用列表；[setEnabledSchemas] 会显式传入避免重复读取。
     */
    fun applyEnabledSchemasToDefaultYaml(
        context: Context,
        schemaIds: List<String> = getEnabledSchemas(context)
    ) {
        if (schemaIds.isEmpty()) return
        val defaultYaml = File(getRimeDir(context), "default.yaml")
        if (!defaultYaml.exists()) return
        try {
            val text = defaultYaml.readText()
            val updated = replaceSchemaListBlock(text, schemaIds)
            if (updated != text) {
                // 原子写：直接覆盖时存储满了或进程被杀，留下的是空文件，启用的方案全没了。
                CellDictionaryStore.writeAtomic(defaultYaml, updated)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write default.yaml schema_list", e)
        }
    }

    // sha256 校验 + 导入保护（纯函数，可单测）
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun streamSha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val dis = DigestInputStream(input, digest)
        val buffer = ByteArray(8192)
        while (dis.read(buffer) != -1) { }
        // 不关闭 dis——调用方负责管理流的生命周期
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun fileSha256(file: File): String? {
        return try {
            FileInputStream(file).use { streamSha256(it) }
        } catch (e: Exception) {
            Log.w(TAG, "sha256 failed for ${file.name}", e)
            null
        }
    }

    /** 多选文件可同时导入，每个包独立暂存并拥有自己的卸载清单。 */
    fun generateImportId(): String = "import_${UUID.randomUUID()}"

    /** 导入归档时禁止覆盖系统文件（保护应用核心配置与系统元数据）。 */
    fun isProtectedImportName(name: String): Boolean {
        val base = name.substringAfterLast('/')
        return base == "default.yaml" ||
               base == "xime.yaml" ||
               base == "custom_phrase.txt" ||
               // 包标点表的另存文件只由 CyIME 在导入时生成（PackageDefaults），包自己带的不收。
               PackageDefaults.isPackageDefaultsFile(base) ||
               name.startsWith(".registry")
    }

    /** macOS Apple Double 资源分支文件（__MACOSX/ 或 ._ 前缀），应当在解压时跳过。 */
    private fun isAppleDouble(name: String): Boolean =
        name.startsWith("__MACOSX/") || name.contains("/._") || name.startsWith("._")

    /** 把归档条目解析到 targetDir 下，越界（zip-slip，如 ../../x）返回 null。 */
    private fun safeChild(targetDir: File, name: String): File? {
        val child = File(targetDir, name)
        return if (child.canonicalPath.startsWith(targetDir.canonicalPath + File.separator)) child else null
    }

    fun getReferencedDictName(context: Context, schemaId: String): String? {
        val schemaFile = File(getRimeDir(context), "$schemaId.schema.yaml")
        if (!schemaFile.exists()) return null
        return try {
            val source = DoublePinyinSchemes.importedLayoutBase(schemaId)
            val content = if (source != null) File(schemaFile.parentFile, "$source.schema.yaml").readText() else schemaFile.readText()
            // matches "  dictionary: wubi86" or "translator/dictionary: wubi86" or inline {dictionary:wubi86}
            val regex = Regex("""dictionary\s*:\s*['\"]?(\w[\w-]*)['\"]?""")
            regex.find(content)?.groupValues?.getOrNull(1)
        } catch (e: Exception) { null }
    }

    fun hasDictFile(context: Context, schemaId: String): Boolean {
        val dictName = getReferencedDictName(context, schemaId) ?: schemaId
        val f = File(getRimeDir(context), "$dictName.dict.yaml")
        return f.exists()
    }

    fun schemaNeedsDict(context: Context, schemaId: String): Boolean {
        val dictName = getReferencedDictName(context, schemaId) ?: schemaId
        return !File(getRimeDir(context), "$dictName.dict.yaml").exists()
    }

    fun getSchemaIssues(context: Context, schemaId: String): List<String> {
        val issues = mutableListOf<String>()
        val schemaFile = File(getRimeDir(context), "$schemaId.schema.yaml")
        if (!schemaFile.exists()) {
            issues.add("缺少 .schema.yaml 文件")
            return issues
        }
        val dictName = getReferencedDictName(context, schemaId) ?: schemaId
        if (!File(getRimeDir(context), "$dictName.dict.yaml").exists()) {
            issues.add("缺少 $dictName.dict.yaml 词典文件，无法编译")
        }
        return issues
    }

    /** The combinations the keyboard can actually switch to after deployment. Call on IO. */
    internal fun keyboardMenuSchemas(context: Context): List<SchemaInfo> {
        val enabled = getEnabledSchemas(context).toSet()
        val languages = LanguagePreferences.enabled(context)
        val schemas = discoverSchemas(context).filter {
            it.schemaId in enabled && it.language in languages && isSchemaCompiled(context, it.schemaId)
        }
        return InputModes.ordered(context, schemas.map(SchemaMeta::toSchemaInfo))
    }

    fun discoverSchemas(context: Context): List<SchemaMeta> {
        val rimeDir = getRimeDir(context)
        if (!rimeDir.exists()) return emptyList<SchemaMeta>().also(InputProfiles::updateInstalled)

        val schemas = mutableListOf<SchemaMeta>()
        val schemaFiles = rimeDir.listFiles { f -> f.name.endsWith(".schema.yaml") }
            ?: return emptyList()

        for (file in schemaFiles) {
            val rawText = runCatching { file.readText().trimStart('\uFEFF') }.getOrNull() ?: continue
            val stem = file.name.removeSuffix(".schema.yaml")
            // 内部编译依赖、辅助码查表和导入词库依赖不是用户可启用的输入方案，仅保留文件参与 Rime 部署。
            if (CyimeInputDefaults.isInternalDependencyYaml(stem, rawText)) continue
            val meta = parseSchemaYamlText(rawText, file.name)?.let {
                if (CyimeInputDefaults.isInternalDependencyYaml(it.schemaId, rawText)) return@let null
                if (!it.languageAssignable) it
                else SchemaLanguageChoice.resolve(it, SchemaLanguageChoice.isAppProvided(context, it.schemaId)) {
                    SchemaLanguageChoice.get(context, it.schemaId)
                }
            }
            if (meta != null) {
                schemas.add(meta)
            }
        }

        schemas.sortBy { it.name }
        InputProfiles.updateInstalled(schemas)
        return schemas
    }

    internal fun parseSchemaYaml(file: File): SchemaMeta? =
        runCatching { file.readText().trimStart('\uFEFF') }.getOrNull()?.let { parseSchemaYamlText(it, file.name) }

    internal fun parseSchemaYamlText(text: String, fileName: String = ""): SchemaMeta? {
        return try {
            val schemaBlock = extractSchemaBlock(text) ?: return null
            val entry = yaml.decodeFromString(SchemaYaml.serializer(), schemaBlock).schema
            if (entry.schemaId.isEmpty()) return null

            val author = parseAuthorFromText(text)
            val dependencies = parseDependenciesFromSchemaBlock(schemaBlock)
            val declared = entry.language?.let {
                InputLanguage.fromId(it.trim().replace('_', '-').substringBefore('-').lowercase(java.util.Locale.ROOT))
            }
            val builtinLanguage = InputProfiles.builtin(entry.schemaId).language
            val isInternal = CyimeInputDefaults.isInternalDependencyYaml(entry.schemaId, text)

            SchemaMeta(
                schemaId = entry.schemaId,
                name = ChineseSchemas.displayName(entry.schemaId, entry.name.ifEmpty { entry.schemaId }),
                version = entry.version,
                author = author,
                description = entry.description ?: "",
                language = declared ?: builtinLanguage,
                scheme = entry.inputScheme?.let(InputScheme::fromId) ?: InputProfiles.builtin(entry.schemaId).scheme,
                languageAssignable = !isInternal && declared == null && builtinLanguage == InputLanguage.UNSPECIFIED,
                generatedLayout = text.lineSequence().firstOrNull() == DoublePinyinScheme.GENERATED_MARK + entry.schemaId &&
                    DoublePinyinScheme.splitLayoutVariant(entry.schemaId) != null,
                dependencies = dependencies,
            )
        } catch (e: Exception) {
            try { Log.w(TAG, "Failed to parse schema file: $fileName, error=${e.message}, skip", e) } catch (_: Exception) {}
            null
        }
    }

    internal fun parseDependenciesFromSchemaBlock(schemaBlock: String): List<String> {
        val lines = schemaBlock.lines()
        val start = lines.indexOfFirst { it.trimStart().startsWith("dependencies:") }
        if (start < 0) return emptyList()
        val header = lines[start]
        val indent = header.length - header.trimStart().length
        val inline = header.substringAfter("dependencies:").trim()
        if (inline.startsWith("[") && inline.endsWith("]")) {
            return inline.removePrefix("[").removeSuffix("]").split(',')
                .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                .filter { it.isNotEmpty() }
        }
        val result = mutableListOf<String>()
        for (line in lines.drop(start + 1)) {
            val trimmed = line.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val lineIndent = line.length - trimmed.length
            if (lineIndent <= indent && !trimmed.startsWith("- ")) break
            if (trimmed.startsWith("- ")) {
                val dep = trimmed.removePrefix("- ").substringBefore(" #").trim()
                    .removeSurrounding("\"").removeSurrounding("'")
                if (dep.isNotEmpty()) result.add(dep)
            }
        }
        return result
    }

    /**
     * 从 YAML 文本中提取顶层 `schema:` 块及其子内容，返回一个可独立解析的 YAML 片段。
     * 避免 kaml 因为文件的其他部分（重复 `__include`、锚点等）而报错。
     */
    internal fun extractSchemaBlock(yamlText: String): String? = topLevelSection(yamlText, "schema")

    /** Isolate metadata without parsing unrelated Rime sections, preserving flow values and indentless lists. */
    internal fun topLevelSection(text: String, key: String): String? {
        val lines = text.lines()
        val firstKey = lines.firstOrNull {
            val t = it.trim()
            t.isNotEmpty() && !t.startsWith('#') && !t.startsWith('%') && t.substringBefore(' ') != "---"
        } ?: return null
        val root = firstKey.length - firstKey.trimStart().length
        val header = "$key:"
        val start = lines.indexOfFirst { line ->
            val t = line.trimStart()
            line.length - t.length == root && t.startsWith(header) && (t.length == header.length || t[header.length].isWhitespace())
        }
        if (start < 0) return null
        val result = mutableListOf(lines[start].drop(root))
        for (line in lines.drop(start + 1)) {
            val t = line.trimStart()
            val indent = line.length - t.length
            if (t.isEmpty() || (indent <= root && t.startsWith('#'))) continue
            val listItem = (key == "switches" || key == "schema_list") && (t == "-" || t.startsWith("- "))
            if (indent <= root && !listItem && !t.startsWith('}') && !t.startsWith(']')) break
            result.add(line.drop(root))
        }
        return result.joinToString("\n")
    }

    private fun parseAuthorFromText(yamlText: String): String {
        val lines = yamlText.lines()
        var inAuthor = false
        for (line in lines) {
            val trimmed = line.trimStart()
            if (!inAuthor && trimmed.startsWith("author:")) {
                val rest = trimmed.removePrefix("author:").trim()
                if (rest.isNotEmpty()) return rest.removeSurrounding("\"").removePrefix("- ").trim()
                inAuthor = true
                continue
            }
            if (inAuthor) {
                if (trimmed.startsWith("- ")) {
                    return trimmed.removePrefix("- ").trim().removeSurrounding("\"")
                }
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                    inAuthor = false
                }
            }
        }
        return ""
    }

    /** 仅从 .schema.yaml 读取显示名，不依赖编译/启用状态。 */
    fun getSchemaDisplayName(context: Context, schemaId: String): String? {
        val file = File(getRimeDir(context), "$schemaId.schema.yaml")
        if (!file.exists()) return null
        return try {
            val entry = yaml.decodeFromString(SchemaYaml.serializer(), file.readText().trimStart('\uFEFF')).schema
            ChineseSchemas.displayName(schemaId, entry.name).ifEmpty { null }
        } catch (e: Exception) {
            try { Log.e(TAG, "Failed to parse schema name for $schemaId", e) } catch (_: Exception) {}
            null
        }
    }

    @Volatile private var recognizerLeads: Pair<String, Set<Char>>? = null

    /**
     * 导入方案作者自己写的 recognizer/patterns 里以固定字符开头的规则（`^V` 计算、`` ^` `` 部件组字）的开头字符（GitHub #118）。
     * 读方案文件、它的 .custom.yaml，再加部署后的 build/<id>.schema.yaml（__include、__patch 展开后的结果）。
     * 不算 default 预设里原样带进来的通用规则（/ 符号、大写），所以不改其他方案原来的按键。
     * 小写字母、数字不算：小写本来就交给 Rime，数字按 #106 的规则走。读不到返回空集。
     */
    fun recognizerLeadChars(context: Context, schemaId: String): Set<Char> {
        recognizerLeads?.takeIf { it.first == schemaId }?.let { return it.second }
        // 按键交给谁要和引擎正在用的那份方案一致，不看改了还没生效的。
        val dir = com.kingzcheung.xime.rime.RimePaths.active(context)
        fun read(file: File) = runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        val leads = runCatching {
            parseRecognizerLeads(read(File(dir, "$schemaId.schema.yaml")), read(File(dir, "$schemaId.custom.yaml")),
                read(File(getBuildDir(context), "$schemaId.schema.yaml")),
                read(File(getBuildDir(context), "default.yaml")).ifEmpty { read(File(dir, "default.yaml")) })
        }.getOrDefault(emptySet())
        // 还没部署完（build 里没有这个方案）时不记住，部署后再读一次。
        if (File(getBuildDir(context), "$schemaId.schema.yaml").isFile) recognizerLeads = schemaId to leads
        return leads
    }

    /**
     * 纯解析：方案的 recognizer: → patterns: 下各条，custom.yaml 里 `recognizer/patterns/<名字>: "..."` 的补丁，
     * 以及部署结果 [buildText] 里的规则（去掉和 [defaultText] 预设里同名同值的通用规则）。
     * 按行读，不整段交给 YAML 解析器：方案里一条重复的键或写法不规范的转义不能让所有规则都读不到。
     */
    internal fun parseRecognizerLeads(schemaText: String, customText: String = "", buildText: String = "",
        defaultText: String = ""): Set<Char> {
        val patterns = recognizerPatterns(schemaText).map { it.second }.toMutableList()
        Regex("""recognizer/patterns/[^:\s]+\s*:\s*(.+)""").findAll(customText).forEach { m ->
            patterns.add(yamlScalar(m.groupValues[1]))
        }
        val preset = recognizerPatterns(defaultText).toSet()
        recognizerPatterns(buildText).filterNot { it in preset }.forEach { patterns.add(it.second) }
        return patterns.mapNotNullTo(LinkedHashSet()) { regexLeadChar(it) }
    }

    /** 顶层 recognizer: 下 patterns: 里每一条（名字, 正则），块写法；读不到返回空。 */
    private fun recognizerPatterns(text: String): List<Pair<String, String>> {
        val block = topLevelSection(text.trimStart('\uFEFF'), "recognizer") ?: return emptyList()
        val lines = block.lines()
        val header = lines.indexOfFirst { it.trimStart().startsWith("patterns:") }
        if (header < 0) return emptyList()
        val indent = lines[header].length - lines[header].trimStart().length
        val entry = Regex("""^\s+("[^"]+"|'[^']+'|[^\s:#][^:]*?)\s*:\s+(.+)$""")
        val result = mutableListOf<Pair<String, String>>()
        for (line in lines.drop(header + 1)) {
            val t = line.trimStart()
            if (t.isEmpty() || t.startsWith("#")) continue
            if (line.length - t.length <= indent) break
            val m = entry.find(line) ?: continue
            result.add(yamlScalar(m.groupValues[1]) to yamlScalar(m.groupValues[2]))
        }
        return result
    }

    /** 一行 YAML 标量：去掉引号；双引号里的 \\ 还原成 \；不带引号时去掉行尾注释。 */
    private fun yamlScalar(raw: String): String {
        val v = raw.trim()
        return when {
            v.length >= 2 && v.startsWith('"') -> v.substring(1, v.lastIndexOf('"').coerceAtLeast(1)).replace("\\\\", "\\")
            v.length >= 2 && v.startsWith('\'') -> v.substring(1, v.lastIndexOf('\'').coerceAtLeast(1)).replace("''", "'")
            else -> v.substringBefore(" #").trim()
        }
    }

    /** `^V…` → V，`` ^\`… `` → `；开头是字符类、分组、点等不是固定字符时为 null。 */
    internal fun regexLeadChar(pattern: String): Char? {
        if (!pattern.startsWith("^") || pattern.length < 2) return null
        val first = pattern[1]
        val c = if (first == '\\') pattern.getOrNull(2)?.takeIf { !it.isLetterOrDigit() } ?: return null
            else first.takeIf { it !in "[(.|?*+{}^$" } ?: return null
        if (c.code !in 0x21..0x7E || c.isLowerCase() || c.isDigit()) return null
        return c
    }

    @Volatile private var bundledSchemaIds: Set<String>? = null

    /**
     * APK 自带的方案：assets 下 rime* 目录里的 *.schema.yaml。读不到 assets 时按自带处理，保持原来的行为。
     */
    fun isBundledSchema(context: Context, schemaId: String): Boolean {
        val ids = bundledSchemaIds ?: runCatching {
            val assets = context.assets
            assets.list("").orEmpty().filter { it.startsWith("rime") }.flatMap { dir ->
                assets.list(dir).orEmpty().filter { it.endsWith(".schema.yaml") }.map { it.removeSuffix(".schema.yaml") }
            }.toSet().takeIf { it.isNotEmpty() }
        }.getOrNull()?.also { bundledSchemaIds = it } ?: return true
        return schemaId in ids
    }

    /**
     * 读取方案顶层 `switches:` 中可展示的开关项（name 或 options 存在且有 states）。
     * 优先读取部署产物 `build/<schema>.schema.yaml`（已合并 `<schema>.custom.yaml` 补丁），
     * 尚未编译时回退源码 `<schema>.schema.yaml`。解析失败或不存在时返回空列表。
     */
    fun getSchemaSwitches(context: Context, schemaId: String): List<SchemaSwitch> =
        resolveSchemaSwitches(
            buildFile = File(getBuildDir(context), "$schemaId.schema.yaml"),
            sourceFile = File(getRimeDir(context), "$schemaId.schema.yaml"),
        )

    /** 优先从部署产物读取（含 .custom.yaml 补丁），产物不存在或未完整生成时回退源文件。 */
    internal fun resolveSchemaSwitches(buildFile: File, sourceFile: File): List<SchemaSwitch> {
        if (buildFile.isFile) {
            val text = runCatching { buildFile.readText().trimStart('\uFEFF') }.getOrNull()
            if (text != null) {
                val block = extractSwitchesBlock(text)
                if (block != null) return parseSchemaSwitchesBlock(block, buildFile.name)
                if (topLevelSection(text, "schema") != null) return emptyList()
            }
        }
        if (!sourceFile.isFile) return emptyList()
        return parseSchemaSwitches(sourceFile)
    }

    /** 纯解析：从 .schema.yaml 读取 switches。 */
    internal fun parseSchemaSwitches(file: File): List<SchemaSwitch> {
        return try {
            val text = file.readText().trimStart('\uFEFF')
            val block = extractSwitchesBlock(text) ?: return emptyList()
            parseSchemaSwitchesBlock(block, file.name)
        } catch (e: Exception) {
            try { Log.w(TAG, "Failed to parse switches for ${file.name}: ${e.message}", e) } catch (_: Exception) {}
            emptyList()
        }
    }

    private fun parseSchemaSwitchesBlock(block: String, fileName: String): List<SchemaSwitch> = try {
        val listNode = yaml.parseToYamlNode(block) as? YamlList ?: return emptyList()
        listNode.items.mapNotNull { item ->
            parseSwitchEntry(item as? YamlMap ?: return@mapNotNull null)
        }
    } catch (e: Exception) {
        try { Log.w(TAG, "Failed to parse switches for $fileName: ${e.message}", e) } catch (_: Exception) {}
        emptyList()
    }

    private fun parseSwitchEntry(entry: YamlMap): SchemaSwitch? {
        val states = (entry["states"] as? YamlList)
            ?.items?.mapNotNull { (it as? YamlScalar)?.content }
            .orEmpty()
        if (states.isEmpty()) return null
        val name = (entry["name"] as? YamlScalar)?.content.orEmpty()
        val options = (entry["options"] as? YamlList)
            ?.items?.mapNotNull { (it as? YamlScalar)?.content }
            .orEmpty()
        val abbrev = parseAbbrev(entry["abbrev"])
        val reset = (entry["reset"] as? YamlScalar)?.content?.trim()?.toIntOrNull()
        return when {
            name.isNotBlank() -> SchemaSwitch(name = name, options = emptyList(), states = states, abbrev = abbrev, reset = reset)
            options.isNotEmpty() -> SchemaSwitch(name = "", options = options, states = states, abbrev = abbrev, reset = reset)
            else -> null
        }
    }

    /** abbrev 可以是单个字符串或每个状态一个的字符串列表。 */
    private fun parseAbbrev(node: YamlNode?): List<String> = when (node) {
        is YamlScalar -> listOf(node.content)
        is YamlList -> node.items.mapNotNull { (it as? YamlScalar)?.content }
        else -> emptyList()
    }

    /**
     * 从 YAML 文本中提取顶层 `switches:` 的列表项内容（不含 `switches:` 头行），
     * 返回一个可独立作为列表解析的 YAML 片段；不存在时返回 null。
     */
    internal fun extractSwitchesBlock(yamlText: String): String? =
        topLevelSection(yamlText, "switches")?.substringAfter("switches:")?.takeIf { it.isNotBlank() }

    /** 内置方案（保持默认启用顺序）。 */
    internal val BUILTIN_SCHEMAS = CyimeInputDefaults.recommended

    /**
     * 内置方案补齐（纯函数）：用户启用列表尾部按 [BUILTIN_SCHEMAS] 顺序追加缺失项，
     * 用户已有顺序与选择保持不变；无缺失时原样返回。
     *
     * 背景：老版本升级用户的 custom.yaml 早于新内置方案（如 t9_pinyin）创建，
     * 列表里没有它 → 方案永不部署 → 切九键引擎侧静默失败（按键无候选）。
     */
    internal fun mergeBuiltinSchemas(enabled: List<String>): List<String> {
        val missing = BUILTIN_SCHEMAS.filter { it !in enabled }
        return if (missing.isEmpty()) enabled else enabled + missing
    }

    /** null 表示没有设置列表；空集合表示用户明确写了 [] / 空列表。 */
    internal fun readEnabledSchemaList(text: String): List<String>? {
        val root = yaml.parseToYamlNode(text) as? YamlMap ?: return null
        val patch = root.entries.entries.firstOrNull { it.key.content == "patch" }?.value as? YamlMap
        val holder = patch ?: root
        val node = holder.entries.entries.firstOrNull { it.key.content == "schema_list" }?.value ?: return null
        return (node as? YamlList)?.items.orEmpty().mapNotNull { item ->
            val map = item as? YamlMap ?: return@mapNotNull null
            (map.entries.entries.firstOrNull { it.key.content == "schema" }?.value as? YamlScalar)
                ?.content?.takeIf { it.isNotBlank() }
        }
    }

    internal fun fallbackNativeSchema(available: Set<String>): List<String> = listOfNotNull(
        CyimeInputDefaults.recommended.firstOrNull { it in available }
            ?: available.firstOrNull { !CyimeInputDefaults.isDependency(it) && it != InputModes.ENGLISH }
            ?: available.firstOrNull()
    )

    /** 部署过程中界面暂用内置列表，迁移只能读取用户实际保存的顺序。 */
    internal fun readSavedEnabledSchemas(context: Context): List<String>? =
        getCustomYamlFile(context).takeIf { it.isFile }?.let { readEnabledSchemaList(it.readText()) }

    fun getEnabledSchemas(context: Context): List<String> {
        val customFile = getCustomYamlFile(context)
        if (File(getRimeDir(context), ASSET_INSTALL_MARKER).exists()) return BUILTIN_SCHEMAS
        // UI can query while assets are still being copied. Return the intended defaults
        // without creating an empty custom list or marking migrations complete.
        if (getRimeDir(context).listFiles().orEmpty().none { it.name.endsWith(".schema.yaml") }) return BUILTIN_SCHEMAS
        try {
            // 第一次写方案列表也在 try 里：存储写满时按内置的列，等写得下再存。
            if (!customFile.exists()) return initializeEnabledSchemas(context)
            val schemas = readEnabledSchemaList(customFile.readText())
            if (schemas != null && schemas.isEmpty()) {
                val available = getRimeDir(context).listFiles().orEmpty().filter { it.name.endsWith(".schema.yaml") }
                    .map { it.name.removeSuffix(".schema.yaml") }.toSet()
                val fallback = fallbackNativeSchema(available)
                setEnabledSchemas(context, fallback)
                // 明确空列表不是旧版本遗漏；不得在下一次读取时又补回全部模式。
                SettingsPreferences.setBuiltinSchemasMerged(context, true)
                SettingsPreferences.getPrefsPublic(context).edit()
                    .putBoolean("japanese_schemas_added_v1", true)
                    .putBoolean("cyime_chinese_defaults_v1", true).apply()
                return fallback
            }
            if (schemas == null) {
                return initializeEnabledSchemas(context)
            }
            if (schemas.isNotEmpty()) {
                // 内置方案补齐只执行一次（新版本首次运行，治老版本升级残留：
                // 列表无 t9_pinyin → 方案永不部署 → 切九键静默失败）。之后用户
                // 在方案管理中移除内置方案是有效选择，不得每次读取强行补回。
                // 补齐写回后 schema_list 计入部署 hash、build 产物按方案校验，
                // 缺失的方案会自动触发重部署。
                val merged = if (SettingsPreferences.isBuiltinSchemasMerged(context)) {
                    schemas
                } else {
                    val m = mergeBuiltinSchemas(schemas)
                    if (m != schemas) {
                        setEnabledSchemas(context, m)
                    }
                    SettingsPreferences.setBuiltinSchemasMerged(context, true)
                    m
                }
                return ChineseSchemas.addOnFirstUpgrade(context, merged)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read custom.yaml", e)
        }

        return BUILTIN_SCHEMAS
    }

    /** No saved schema list: offer the same installed modes as the bundled first-install template. */
    private fun initializeEnabledSchemas(context: Context): List<String> {
        val available = getRimeDir(context).listFiles().orEmpty().filter { it.name.endsWith(".schema.yaml") }
            .map { it.name.removeSuffix(".schema.yaml") }.toSet()
        val defaults = CyimeInputDefaults.firstDefaults(freshInstall = true).filter { it in available }
            .ifEmpty { fallbackNativeSchema(available) }
        setEnabledSchemas(context, defaults)
        SettingsPreferences.setBuiltinSchemasMerged(context, true)
        return ChineseSchemas.addOnFirstUpgrade(context, defaults)
    }

    fun setEnabledSchemas(context: Context, requestedIds: List<String>) {
        val available = getRimeDir(context).listFiles().orEmpty().filter { it.name.endsWith(".schema.yaml") }
            .map { it.name.removeSuffix(".schema.yaml") }.toSet()
        // Rime 始终需要一个底层方案支撑固定英文模式；依赖方案不成为独立入口。
        val normalized = CyimeInputDefaults.withCompanions(CyimeInputDefaults.canonicalIds(requestedIds, available), available)
        val schemaIds = normalized.ifEmpty { fallbackNativeSchema(available) }
        val customFile = getCustomYamlFile(context)
        var changed = !customFile.exists()
        if (!customFile.exists()) {
            // 首次写入以 app 固定模板为基底（含 menu/page_size 等默认 patch），
            // 不再把整文件重写成只剩 schema_list 的空壳——那会丢掉 default.custom.yaml
            // 的全部补丁（menu/page_size 丢失后每页候选数漂移回引擎兜底值 5）
            if (!copyBuiltinDefaultCustom(context, customFile)) {
                // 模板复制失败兜底：保留旧行为，至少保证文件存在（getEnabledSchemas
                // 以文件存在为前提）且 schema_list 有效
                writeSchemaListOnlyCustom(customFile, schemaIds)
                applyEnabledSchemasToDefaultYaml(context, schemaIds)
                enabledChanges.tryEmit(Unit)
                return
            }
        }
        // 只替换 schema_list 块，保留 menu/switcher/key_binder 等其余 patch
        try {
            val text = customFile.readText()
            val updated = replaceSchemaListBlock(text, schemaIds)
            if (updated != text) {
                CellDictionaryStore.writeAtomic(customFile, updated)
                changed = true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write custom.yaml schema_list", e)
        }
        // F1: 同步写进 default.yaml，确保 librime 真正编译启用的方案
        applyEnabledSchemasToDefaultYaml(context, schemaIds)
        if (changed) enabledChanges.tryEmit(Unit)
    }

    private fun writeSchemaListOnlyCustom(customFile: File, schemaIds: List<String>) {
        val sb = StringBuilder()
        sb.appendLine("patch:")
        sb.appendLine("  schema_list:")
        for (id in schemaIds) {
            sb.appendLine("    - schema: $id")
        }
        CellDictionaryStore.writeAtomic(customFile, sb.toString())
    }

    /** 复制 app 固定的 assets/default.custom.yaml 模板（assets 根与 rime 目录同名，与 RimeConfigHelper 同步的是同一份）。 */
    private fun copyBuiltinDefaultCustom(context: Context, target: File): Boolean {
        return try {
            context.assets.open(CUSTOM_YAML).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to copy builtin $CUSTOM_YAML", e)
            // 存储写满时会留下截断的文件；不删的话以后一直当作已经有了，模板再也不复制。
            target.delete()
            false
        }
    }

    fun toggleSchema(context: Context, schemaId: String) {
        val enabled = getEnabledSchemas(context).toMutableList()
        if (schemaId in enabled) {
            enabled.remove(schemaId)
        } else {
            enabled.add(schemaId)
        }
        setEnabledSchemas(context, enabled)
    }

    fun isSchemaEnabled(context: Context, schemaId: String): Boolean {
        return schemaId in getEnabledSchemas(context)
    }

    /** 两个卸载入口使用同一个结果，失败时不改启用列表、下载文件或市场标记。 */
    suspend fun uninstallPackage(context: Context, packageId: String): UninstallResult {
        val result = SchemaManifestManager.uninstallWithManifest(context, packageId)
        if (!result.success) return result
        SettingsPreferences.removeInstalledMarketId(context, packageId)
        // 包的标点表随包删了：去掉指向它的补丁；同一方案还在别的包里的，改指那个包的。
        runCatching { PackageDefaults.sync(context) }
            .onFailure { FileLogger.e(TAG, "uninstallPackage: package punctuation failed", it) }
        val available = discoverSchemas(context).map { it.schemaId }.toSet()
        val previous = getEnabledSchemas(context)
        val remaining = previous.filter { it in available }
        if (remaining != previous) setEnabledSchemas(context, remaining)
        val current = SettingsPreferences.getCurrentSchema(context)
        if (current !in available) {
            val fallback = remaining.firstOrNull() ?: fallbackNativeSchema(available).firstOrNull()
            if (fallback != null) {
                SettingsPreferences.setCurrentSchema(context, fallback)
                // 下次启动按「该语言选中的方案」恢复（InputProfile），只回退 currentSchema 会继续指向已删的包。
                InputModes.selectProfile(context, fallback)
            }
        }
        return result
    }

    suspend fun deleteSchemaFiles(context: Context, schemaId: String): Boolean =
        uninstallPackage(context, schemaId).success

    /** [packageId]：压缩包存进 market/ 的目录名，由 [ImportManager] 接着安装。 */
    data class ImportResult(val success: Boolean, val installedDirect: Boolean = false, val packageId: String? = null,
                            /** 没导入成的原因，说得清才有。 */ val reason: String? = null,
                            /** 导入成了、要告诉用户的一句（转了编码）。 */ val note: String? = null)

    /**
     * 先写到旁边的临时文件，写完、[check] 没说有问题，再一次换上。引擎正映射着旧的语法模型，原地改写会让输入法崩溃；
     * 没写完（存储满、文件读不下去）也不会留下半个。[check] 返回问题就不换，原来的文件不动。
     * 进程被杀留下的临时文件由 [StorageHousekeeping] 下次启动时清掉。
     */
    internal fun replaceFile(target: File, input: java.io.InputStream, check: (File) -> String? = { null }): String? {
        target.parentFile?.mkdirs()
        // 不带原来的文件名：名字长的再加一截会超过系统上限。
        val pending = File(target.parentFile, ".import.${java.util.UUID.randomUUID()}.installing")
        try {
            input.use { source -> pending.outputStream().use { output -> source.copyTo(output) } }
            check(pending)?.let { return it }
            java.nio.file.Files.move(pending.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return null
        } finally {
            pending.delete()
        }
    }

    /** 导入时写不进去的原因：存储满了直说，别的给不出人话就不给。 */
    private fun writeFailure(error: Exception): String? =
        if (listOf("ENOSPC", "No space left").any { it in error.message.orEmpty() }) "手机存储空间不够" else null

    /** 判断文件名是否为压缩包。 */
    fun isArchive(name: String): Boolean =
        name.endsWith(".zip", ignoreCase = true) ||
        name.endsWith(".tar.gz", ignoreCase = true) ||
        name.endsWith(".tgz", ignoreCase = true)

    /** 判断文件名是否为图片（背景图等，导入到 themes/）。 */
    fun isImage(name: String): Boolean =
        name.endsWith(".jpg", ignoreCase = true) ||
        name.endsWith(".jpeg", ignoreCase = true) ||
        name.endsWith(".png", ignoreCase = true)

    /** 判断文件名是否为字体文件（导入到 fonts/）。 */
    fun isFont(name: String): Boolean =
        name.endsWith(".ttf", ignoreCase = true) ||
        name.endsWith(".otf", ignoreCase = true) ||
        name.endsWith(".woff", ignoreCase = true) ||
        name.endsWith(".woff2", ignoreCase = true)

    /** fonts 目录：rime/fonts/，存放用户导入的自定义字体。 */
    fun getFontsDir(context: Context): File =
        File(getRimeDir(context), "fonts")

    /** themes 目录：rime/themes/，存放用户导入或自定义的背景图片。 */
    fun getThemesDir(context: Context): File =
        File(getRimeDir(context), "themes")

    /**
     * 某些 Android 内容提供器会将未知 MIME 类型的文件（如 .yaml）自动追加 .txt 后缀，
     * 导致 xime.custom.yaml 变成 xime.custom.yaml.txt。此处修复已知情况。
     */
    fun sanitizeDisplayName(name: String): String {
        return when {
            name.endsWith(".yaml.txt", ignoreCase = true) -> name.dropLast(4)
            else -> name
        }
    }

    /**
     * 统一保存导入的文件：
     * - 压缩包（zip/tar.gz/tgz）→ market/{importId}/，等待用户手动安装
     * - 非压缩包（yaml/txt/bin 等）→ 直接放入 rime/
     * 所有导入路径（文件选择器、无线导入、URL 下载等）最终都汇聚于此。
     */
    suspend fun saveImportedFile(
        context: Context,
        displayName: String,
        inputStream: java.io.InputStream,
        autoEnable: Boolean = true,
        stageSchemeFiles: Boolean = false,
    ): ImportResult = withContext(Dispatchers.IO) {
        val name = GrammarModelFile.storedName(sanitizeDisplayName(displayName))
        if (isFont(name)) {
            // 字体文件：保存到 rime/fonts/，供自定义字体功能使用
            val fontsDir = getFontsDir(context)
            try {
                replaceFile(File(fontsDir, name), inputStream)
                FileLogger.i(TAG, "Imported $name -> rime/fonts/")
                ImportResult(true)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to import font $name", e)
                ImportResult(false, reason = writeFailure(e))
            }
        } else if (isImage(name)) {
            // 图片：背景图等，保存到 rime/themes/，供主题使用
            val themesDir = getThemesDir(context)
            try {
                replaceFile(File(themesDir, name), inputStream)
                FileLogger.i(TAG, "Imported $name -> rime/themes/")
                runCatching { com.kingzcheung.xime.ui.theme.KeyboardThemes.reload(context) }
                ImportResult(true)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to import image $name", e)
                ImportResult(false, reason = writeFailure(e))
            }
        } else if (isArchive(name) || (stageSchemeFiles &&
                (name.endsWith(".schema.yaml") || name.endsWith(".dict.yaml")))) {
            // 压缩包：先存进 market/，由 ImportManager 接着安装（同名文件冲突时留在这里等用户确认）
            val importId = generateImportId()
            val pkgDir = getMarketDir(context, importId)
            try {
                pkgDir.mkdirs()
                val archiveFile = File(pkgDir, name)
                inputStream.use { input ->
                    archiveFile.outputStream().use { output -> input.copyTo(output) }
                }
                FileLogger.i(TAG, "Imported $name -> $importId (not installed yet)")
                ImportResult(true, packageId = importId)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to import archive $name", e)
                try { if (pkgDir.exists()) pkgDir.deleteRecursively() } catch (_: Exception) {}
                ImportResult(false, reason = writeFailure(e))
            }
        } else {
            // 非压缩包：直接放入 rime/ 目录，不经过 market
            val rimeDir = getRimeDir(context)
            try {
                var encodingNote: String? = null
                replaceFile(File(rimeDir, name), inputStream) {
                    if (ImportedTextEncoding.isText(name))
                        encodingNote = runCatching { ImportedTextEncoding.note(name, ImportedTextEncoding.fixInPlace(it)) }.getOrNull()
                    if (GrammarModelFile.isGrammar(name)) GrammarModelFile.problem(it) else null
                }?.let { return@withContext ImportResult(false, reason = it) }
                // 如果是 .schema.yaml 文件，自动启用
                if (autoEnable && name.endsWith(".schema.yaml")) {
                    val schemaId = name.removeSuffix(".schema.yaml")
                    val enabled = getEnabledSchemas(context).toMutableList()
                    if (schemaId !in enabled) {
                        enabled.add(schemaId)
                        setEnabledSchemas(context, enabled)
                    }
                }
                if (name == "xime.custom.yaml") {
                    runCatching {
                        KeysConfigHelper.loadConfig(context)
                        com.kingzcheung.xime.ui.theme.KeyboardThemes.reload(context)
                    }.onFailure { FileLogger.w(TAG, "saveImportedFile: frontend config reload skipped: ${it.message}") }
                }
                FileLogger.i(TAG, "Imported $name -> rime/ (direct)")
                ImportResult(true, installedDirect = true, note = encodingNote)
            } catch (e: Exception) {
                FileLogger.e(TAG, "Failed to import $name directly", e)
                ImportResult(false, reason = writeFailure(e))
            }
        }
    }

    suspend fun importSchemaFile(context: Context, uri: Uri): ImportResult {
        return withContext(Dispatchers.IO) {
            val displayName = getFileName(context, uri) ?: return@withContext ImportResult(false)

            val inputStream = when (uri.scheme) {
                "file" -> java.io.FileInputStream(uri.path!!)
                else -> context.contentResolver.openInputStream(uri)
            } ?: return@withContext ImportResult(false)

            saveImportedFile(context, displayName, inputStream)
        }
    }

    /**
     * 找到所有 .schema.yaml 文件所在的共同父目录作为基目录。
     * 例如 zip 结构为 rime-ice-main/rime_ice.schema.yaml，
     * 则返回 "rime-ice-main/"，解压时剥离此前缀。
     * 基目录下的子目录（如 cn_dicts/）会原样保留。
     */
    internal fun findSchemaBaseDir(entryNames: List<String>): String {
        val schemaEntries = entryNames.filter { it.endsWith(".schema.yaml") }
        if (schemaEntries.isEmpty()) {
            // 无 .schema.yaml 的包(如 rime-essay 只含 essay.txt、rime-prelude 含 symbols.yaml）：
            // 若所有条目同处唯一壳目录（GitHub 归档形如 <repo>-<branch>/），剥掉它，
            // 否则文件会落进子目录（rime/rime-essay-master/essay.txt）导致 rime 读不到。
            val files = entryNames.filter { it.isNotBlank() }
            if (files.isEmpty() || files.any { !it.contains('/') }) return ""
            val tops = files.map { it.substringBefore('/') }.distinct()
            return if (tops.size == 1) "${tops[0]}/" else ""
        }
        // 获取所有 .schema.yaml 的父目录
        val parentDirs = schemaEntries.map { name ->
            val idx = name.lastIndexOf('/')
            if (idx >= 0) name.substring(0, idx + 1) else ""
        }.distinct()
        // 如果所有 .schema.yaml 在同一个父目录下，返回该目录作为基目录
        if (parentDirs.size == 1) {
            return parentDirs[0]
        }
        // 在不同目录下，找最长公共前缀
        val commonPrefix = parentDirs.reduce { a, b -> a.commonPrefixWith(b) }
        val idx = commonPrefix.lastIndexOf('/')
        return if (idx >= 0) commonPrefix.substring(0, idx + 1) else ""
    }

    // 多平台发行包常把 Rime、Fcitx 和其它码表放在并列目录；只安装选定 Rime 根下的资源。
    private fun archiveTarget(entry: String, baseDir: String): String? =
        entry.takeIf { it.startsWith(baseDir) }?.removePrefix(baseDir)

    private fun importZip(context: Context, uri: Uri, targetDir: File): Boolean {
        try {
            // 第一趟：收集文件名以检测共同根目录
            val entryNames = mutableListOf<String>()
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && !isAppleDouble(entry.name)) entryNames.add(entry.name)
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: return false

            val baseDir = findSchemaBaseDir(entryNames)
            if (baseDir.isNotEmpty()) {
                Log.i(TAG, "Found schema base directory: $baseDir, will strip it on extraction")
            }

            // 第二趟：解压文件，剥离基目录前缀
            val importedSchemas = mutableSetOf<String>()
            var extractedCount = 0
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val originalName = entry.name
                        val name = archiveTarget(originalName, baseDir)
                        if (name != null && !entry.isDirectory && !isAppleDouble(originalName) && !isProtectedImportName(name)) {
                            val file = safeChild(targetDir, name)
                            if (file == null) {
                                Log.w(TAG, "Skip unsafe path: $name")
                            } else {
                                file.parentFile?.mkdirs()
                                FileOutputStream(file).use { output ->
                                    zis.copyTo(output)
                                }
                                extractedCount++

                                when {
                                    name.endsWith(".schema.yaml") ->
                                        importedSchemas.add(name.removeSuffix(".schema.yaml").substringAfterLast('/'))
                                    name.endsWith(".dict.yaml") ->
                                        importedSchemas.add(name.removeSuffix(".dict.yaml").substringAfterLast('/'))
                                }

                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            Log.i(TAG, "Imported zip: $extractedCount files extracted, schemas: $importedSchemas")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import zip", e)
            return false
        }
    }

    /**
     * 从 URL 下载文件到 market/{schemeId}/ 目录（仅下载，不解压）。
     * 支持任意文件类型（zip、tar.gz、yaml 等）。
     */
    /** 下载结果：success + sha256 校验状态（null=未提供, true=通过, false=不通过）。 */
    data class DownloadResult(val success: Boolean, val sha256Verified: Boolean? = null)

    suspend fun downloadToMarket(
        context: Context,
        url: String,
        schemeId: String,
        fileName: String,
        expectedSha256: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): DownloadResult = withContext(Dispatchers.IO) {
        val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Xime:SchemaDownload")
        wakeLock.setReferenceCounted(false)
        wakeLock.acquire(5 * 60 * 1000L)
        try {
            val schemeDir = getMarketDir(context, schemeId)
            if (!schemeDir.exists()) schemeDir.mkdirs()
            val targetFile = File(schemeDir, fileName)

            downloadClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "Download failed: ${response.code} $url")
                    return@withContext DownloadResult(false)
                }
                val body = response.body ?: return@withContext DownloadResult(false)
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L
                val md = if (!expectedSha256.isNullOrBlank()) MessageDigest.getInstance("SHA-256") else null
                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buf = ByteArray(8192)
                        var n = input.read(buf)
                        while (n >= 0) {
                            output.write(buf, 0, n)
                            md?.update(buf, 0, n)
                            downloadedBytes += n
                            if (totalBytes > 0) onProgress(downloadedBytes, totalBytes)
                            n = input.read(buf)
                        }
                    }
                }
                if (md != null && !expectedSha256.isNullOrBlank()) {
                    val actual = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                        Log.e(TAG, "sha256 mismatch for $url: expected=${expectedSha256.trim()} actual=$actual")
                        targetFile.delete()
                        return@withContext DownloadResult(false, sha256Verified = false)
                    }
                    Log.i(TAG, "Downloaded (sha256 verified): ${targetFile.absolutePath}")
                    DownloadResult(true, sha256Verified = true)
                } else {
                    val valid = validateArchive(targetFile)
                    if (!valid) {
                        Log.e(TAG, "Archive validation failed for $url, file is corrupted")
                        targetFile.delete()
                        return@withContext DownloadResult(false)
                    }
                    Log.i(TAG, "Downloaded (unverified, archive validated): ${targetFile.absolutePath}")
                    DownloadResult(true, sha256Verified = null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "downloadToMarket failed: $url", e)
            val schemeDir = getMarketDir(context, schemeId)
            val targetFile = File(schemeDir, fileName)
            if (targetFile.exists()) targetFile.delete()
            if (schemeDir.exists() && schemeDir.listFiles().isNullOrEmpty()) {
                schemeDir.delete()
            }
            DownloadResult(false)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    /**
     * 验证压缩包完整性：zip 尝试列出条目，tar.gz 尝试读取首条。
     * 非归档文件直接返回 true（无法校验）。
     */
    private fun validateArchive(file: File): Boolean {
        val name = file.name
        return try {
            when {
                name.endsWith(".zip", ignoreCase = true) -> {
                    java.util.zip.ZipFile(file).use { zip -> zip.entries().hasMoreElements() }
                }
                name.endsWith(".tar.gz", ignoreCase = true) || name.endsWith(".tgz", ignoreCase = true) -> {
                    org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
                        java.util.zip.GZIPInputStream(file.inputStream())
                    ).use { tar -> tar.nextTarEntry != null }
                }
                else -> true // 非归档文件无法校验
            }
        } catch (e: Exception) {
            FileLogger.e(TAG, "Archive validation failed for ${file.name}", e)
            false
        }
    }

    /**
     * 从 URL 下载压缩包并解压进 rime 目录。
     * @param expectedSha256 非空时，下载落临时文件并校验 SHA-256；不符则不落盘、返回 false。
     *                       为空/空白时保持原有行为（不校验）。
     */
    /**
     * 从 URL 下载文件（不限格式），通过 [saveImportedFile] 统一存入 rime/ 或 market/。
     * @param archiveName 文件名，为空时从 URL 末段自动推断。
     */
    suspend fun importFromUrl(
        context: Context,
        url: String,
        expectedSha256: String? = null,
        archiveName: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val fileName = archiveName ?: url.substringAfterLast("/").takeIf { it.isNotBlank() }
                ?: "download"
            val tmpFile = File.createTempFile("import_", ".tmp", context.cacheDir)

            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build()
                val sha256Ok = client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(TAG, "Download failed: ${response.code} $url")
                        return@withContext false
                    }
                    val body = response.body ?: return@withContext false
                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    val md = MessageDigest.getInstance("SHA-256")
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(8192)
                            var n = input.read(buf)
                            while (n >= 0) {
                                output.write(buf, 0, n)
                                md.update(buf, 0, n)
                                downloadedBytes += n
                                if (totalBytes > 0) onProgress(downloadedBytes, totalBytes)
                                n = input.read(buf)
                            }
                        }
                    }
                    if (!expectedSha256.isNullOrBlank()) {
                        val actual = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                            Log.e(TAG, "sha256 mismatch for $url")
                            return@withContext false
                        }
                    }
                    true
                }
                if (!sha256Ok) return@withContext false

                // 通过统一函数保存
                val result = saveImportedFile(context, fileName, tmpFile.inputStream())
                Log.i(TAG, "Imported from url $url -> ${if (result.installedDirect) "rime/" else "market/"} ($fileName)")
                result.success
            } finally {
                tmpFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import from URL: $url", e)
            false
        }
    }

    internal fun importZipFromStream(inputStream: InputStream, targetDir: File): Boolean {
        return try {
            // 保存到临时文件，以便两趟处理（检测共同根目录 + 解压）
            val tempFile = File.createTempFile("rime_import_", ".zip", targetDir)
            try {
                tempFile.outputStream().use { output -> inputStream.copyTo(output) }
                importZipFromFile(tempFile, targetDir)
            } finally {
                tempFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract zip stream", e)
            false
        }
    }

    private fun importZipFromFile(zipFile: File, targetDir: File, onPackageDefaults: ((String) -> Unit)? = null): Boolean {
        return try {
            // 第一趟：收集文件名以检测共同根目录（排除 Apple Double）
            val entryNames = mutableListOf<String>()
            ZipFile(zipFile).use { zip ->
                zip.entries().asSequence().forEach { entry ->
                    if (!entry.isDirectory && !isAppleDouble(entry.name)) {
                        entryNames.add(entry.name)
                    }
                }
            }

            val baseDir = findSchemaBaseDir(entryNames)
            if (baseDir.isNotEmpty()) {
                Log.i(TAG, "Found schema base directory: $baseDir, will strip it on extraction")
            }

            // 第二趟：解压
            var count = 0
            ZipFile(zipFile).use { zip ->
                zip.entries().asSequence().forEach { entry ->
                    val originalName = entry.name
                    if (entry.isDirectory || isAppleDouble(originalName)) return@forEach
                    val name = archiveTarget(originalName, baseDir) ?: return@forEach
                    if (name == "default.yaml" && onPackageDefaults != null && entry.size in 1L..262144L) {
                        zip.getInputStream(entry).bufferedReader().use { onPackageDefaults(it.readText()) }
                    }
                    val file = if (isProtectedImportName(name)) null else safeChild(targetDir, name)
                    if (file == null) {
                        FileLogger.d(TAG, "Skip protected/unsafe entry: $name")
                    } else {
                        file.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(file).use { output -> input.copyTo(output) }
                        }
                        count++
                        FileLogger.d(TAG, "Extracted zip entry: $name")
                    }
                }
            }
            FileLogger.i(TAG, "Extracted $count files from zip stream")
            count > 0
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to extract zip file", e)
            false
        }
    }

    internal fun importTarGzFromStream(inputStream: InputStream, targetDir: File): Boolean {
        return try {
            // 落临时文件后走文件版（统一 gunzip + zip-slip/受保护文件 防护）
            val tempFile = File.createTempFile("rime_import_", ".tar.gz", targetDir)
            try {
                tempFile.outputStream().use { output -> inputStream.copyTo(output) }
                importTarGzFromFile(tempFile, targetDir)
            } finally {
                tempFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract tar.gz stream", e)
            false
        }
    }

    private fun importTarGzFromFile(tarGzFile: File, targetDir: File, onPackageDefaults: ((String) -> Unit)? = null): Boolean {
        return try {
            // 第一趟：收集文件名以检测共同根目录（排除 Apple Double）
            val entryNames = mutableListOf<String>()
            TarArchiveInputStream(GzipCompressorInputStream(tarGzFile.inputStream().buffered())).use { tarIn ->
                var entry = tarIn.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && !isAppleDouble(entry.name)) {
                        entryNames.add(entry.name)
                    }
                    entry = tarIn.nextEntry
                }
            }

            val baseDir = findSchemaBaseDir(entryNames)
            if (baseDir.isNotEmpty()) {
                Log.i(TAG, "Found schema base directory in tar.gz: $baseDir, will strip it")
            }

            // 第二趟：解压
            var count = 0
            TarArchiveInputStream(GzipCompressorInputStream(tarGzFile.inputStream().buffered())).use { tarIn ->
                var entry = tarIn.nextEntry
                while (entry != null) {
                    val originalName = entry.name
                    if (entry.isDirectory || isAppleDouble(originalName)) {
                        entry = tarIn.nextEntry
                        continue
                    }
                    val name = archiveTarget(originalName, baseDir)
                    if (name == "default.yaml" && onPackageDefaults != null && entry.size in 1L..262144L) {
                        onPackageDefaults(tarIn.bufferedReader().readText())
                    }
                    val file = if (name == null || isProtectedImportName(name)) null else safeChild(targetDir, name)
                    if (file == null) {
                    } else {
                        file.parentFile?.mkdirs()
                        FileOutputStream(file).use { output -> tarIn.copyTo(output) }
                        count++
                    }
                    entry = tarIn.nextEntry
                }
            }
            Log.i(TAG, "Extracted $count files from tar.gz")
            count > 0
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract tar.gz", e)
            false
        }
    }

    private fun getFileName(context: Context, uri: Uri): String? {
        val cursor = context.contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) {
                    return it.getString(nameIndex)
                }
            }
        }
        return uri.lastPathSegment
    }
}
