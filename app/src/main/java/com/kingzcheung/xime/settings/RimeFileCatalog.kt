package com.kingzcheung.xime.settings

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Rime 工作目录（files/rime）的文件分类、安全保护与中文归属解析（纯函数可单测）。
 *
 * 设计目标：
 * 1. 默认隐藏并严禁删除内部维护文件（.cyime-*）、编译产物（build/、*.bin、*.gram）、
 *    用户数据库（*.userdb、installation.yaml、user.yaml）和内部编译依赖。
 * 2. 为用户配置文件提供基于真实方案元数据与依赖关系的中文说明，不再凭 UUID 或英文文件名盲猜。
 * 3. 识别文件名含多余空格的异常短语文件（如 `custom_phrase .txt`）并明确警示。
 */
enum class RimeFileCategory {
    /** 用户可直接查看/管理的方案、词典、短语和补丁文件。 */
    USER_CONFIG,
    /** 用户学习记录与核心运行数据（.userdb / installation.yaml / user.yaml 等），受保护不可误删。 */
    USER_DATA_PROTECTED,
    /** CyIME 或 Rime 内部维护与系统核心文件（.cyime-* / default.yaml / xime.yaml / 内部依赖等），受保护不可删除。 */
    INTERNAL_SYSTEM_PROTECTED,
    /** 编译生成物与二进制缓存（build/ / *.bin / *.gram），自动生成，受保护不可手动删除。 */
    INTERNAL_CACHE_PROTECTED,
}

data class RimeFileMetadata(
    val category: RimeFileCategory,
    val subtitle: String,
    val ownerSchemaId: String? = null,
    val ownerDisplayName: String? = null,
    val canDelete: Boolean = true,
    val hiddenByDefault: Boolean = false,
    val warning: String? = null,
)

/** 方案详情页与文件管理器共用的元信息索引。 */
data class RimeFileIndex(
    val schemaNames: Map<String, String> = emptyMap(),
    val customLayoutNames: Map<String, String> = emptyMap(),
    val dictOwners: Map<String, List<String>> = emptyMap(),
    val schemaDependencies: Map<String, List<String>> = emptyMap(),
)

/** 卸载第三方方案包或松散导入方案前的安全影响分析。 */
data class SchemaUninstallImpact(
    val packageId: String?,
    val displayName: String,
    val filesToRemove: List<String>,
    val sharedFilesKept: List<String>,
    val userFilesKept: List<String>,
    val dependentEnabledSchemas: List<String>,
)

object RimeFileCatalog {
    private val PROTECTED_DIRS = setOf("build", "sync", "azookey", "cyime_cells", ".github", ".manifests")
    private val PROTECTED_RESOURCE_DIRS = mapOf(
        "cn_dicts" to "内置中文词库目录 · 受保护",
        "en_dicts" to "内置英文词库目录 · 受保护",
        "opencc" to "繁简转换词表 · 受保护",
        "lua" to "Lua 扩展脚本",
        "themes" to "主题与背景图片",
        "fonts" to "自定义字体",
    )
    private val INTERNAL_DATA_FILES = setOf(
        "installation.yaml",
        "user.yaml",
        "user.yaml.saving",
        "cyime-hidden-candidates.txt",
        "cyime_en_memory.txt",
        "cyime_english_weights.txt",
        "cyime_k14_aliases.tsv",
        "cyime_cantonese.txt",
        "cyime_japanese.txt",
        "cyime_korean.txt",
        "cyime_particle_shortcuts.yaml",
    )

    fun buildIndex(context: Context): RimeFileIndex {
        val rimeDir = SchemaManager.getRimeDir(context)
        val layouts = runCatching { CustomKeyboardLayouts.load(context) }.getOrDefault(emptyList())
        val schemas = runCatching { SchemaManager.discoverSchemas(context) }.getOrDefault(emptyList())
        return buildIndex(rimeDir, schemas, layouts)
    }

    internal fun buildIndex(
        rimeDir: File,
        schemas: List<SchemaMeta>,
        customLayouts: List<CustomKeyboardLayout>,
    ): RimeFileIndex {
        val customNames = (BuiltinLetterLayouts.all + customLayouts).associate { it.id to it.name }
        val schemaNames = linkedMapOf<String, String>()
        val dictOwners = linkedMapOf<String, MutableList<String>>()
        val schemaDeps = linkedMapOf<String, List<String>>()

        for (schema in schemas) {
            val clean = schema.toSchemaInfo().cleanDisplayName
            schemaNames[schema.schemaId] = clean
            if (schema.dependencies.isNotEmpty()) {
                schemaDeps[schema.schemaId] = schema.dependencies
            }
            val dict = readReferencedDict(File(rimeDir, "${schema.schemaId}.schema.yaml"))
            if (dict != null) {
                dictOwners.getOrPut(dict) { mutableListOf() }.let { list ->
                    if (clean !in list) list.add(clean)
                }
            }
        }
        for ((id, name) in customNames) {
            schemaNames.putIfAbsent(id, name)
        }
        return RimeFileIndex(
            schemaNames = schemaNames,
            customLayoutNames = customNames,
            dictOwners = dictOwners,
            schemaDependencies = schemaDeps,
        )
    }

    /**
     * 对任意 rime/ 下的文件或目录分类，给出安全删除权限、默认显隐状态和中文归属说明。
     * 受保护目录里的东西一样受保护：日语学习记录 `azookey/memory`、`sync/` 里的学习记录备份，只看自己的名字会被当成
     * 普通配置删掉。
     */
    fun classify(
        relativePath: String,
        isDirectory: Boolean,
        index: RimeFileIndex = RimeFileIndex(),
    ): RimeFileMetadata {
        val own = classifyByName(relativePath, isDirectory, index)
        if (!own.canDelete) return own
        val parts = relativePath.replace('\\', '/').trim('/').split('/').filter { it.isNotEmpty() }
        for (depth in parts.size - 1 downTo 1) {
            val parent = classifyByName(parts.take(depth).joinToString("/"), true, index)
            // 只跟着学习数据、内部隐藏目录走；内置词库、lua 这些可见目录里的文件照旧
            if (!parent.canDelete && (parent.category == RimeFileCategory.USER_DATA_PROTECTED || parent.hiddenByDefault)) {
                return own.copy(
                    category = parent.category,
                    subtitle = "${parent.subtitle.substringBefore(" · ")}里的文件 · 受保护",
                    canDelete = false,
                )
            }
        }
        return own
    }

    private fun classifyByName(
        relativePath: String,
        isDirectory: Boolean,
        index: RimeFileIndex,
    ): RimeFileMetadata {
        val normalized = relativePath.replace('\\', '/').trimStart('/')
        val name = normalized.substringAfterLast('/')

        // 学习记录导出的快照（Rime 同步时写的 *.userdb.txt），删了就少一份能恢复的学习记录
        if (!isDirectory && name.endsWith(".userdb.txt", ignoreCase = true)) {
            return RimeFileMetadata(
                category = RimeFileCategory.USER_DATA_PROTECTED,
                subtitle = "用户学习词库快照 · 受保护",
                canDelete = false,
                hiddenByDefault = true,
            )
        }

        // 1. 点开头的内部维护文件（.cyime-bundled-manifest / .cyime-bundled-revision / .cyime-missing-glyphs 等）
        if (name.startsWith(".")) {
            val desc = when {
                name == ".cyime-bundled-manifest" -> "内置资源校验清单 · 受保护"
                name == ".cyime-bundled-revision" -> "内置资源版本标记 · 受保护"
                name == ".cyime-missing-glyphs" -> "缺字检测缓存 · 受保护"
                name == ".github" -> "内部仓库元数据 · 受保护"
                else -> "内部维护文件 · 受保护"
            }
            return RimeFileMetadata(
                category = RimeFileCategory.INTERNAL_SYSTEM_PROTECTED,
                subtitle = desc,
                canDelete = false,
                hiddenByDefault = true,
            )
        }

        // 2. 用户词库目录 *.userdb（包含学习记录，绝对禁止直接显示删除按钮）
        if (name.endsWith(".userdb", ignoreCase = true) || normalized.contains(".userdb/")) {
            val stem = name.removeSuffix(".userdb")
            val owner = resolveOwnerName(stem, index)
            val label = if (owner != null) "$owner · 用户学习词库（受保护）" else "用户学习词库 · 受保护"
            return RimeFileMetadata(
                category = RimeFileCategory.USER_DATA_PROTECTED,
                subtitle = label,
                ownerSchemaId = stem.takeIf { it in index.schemaNames },
                ownerDisplayName = owner,
                canDelete = false,
                hiddenByDefault = true,
            )
        }

        // 3. 编译目录与二进制产物（.gram 为用户导入的 octagram 语法模型，保留可见可管理，#1249）
        if (normalized == "build" || normalized.startsWith("build/") ||
            (!isDirectory && name.endsWith(".bin", ignoreCase = true))
        ) {
            return RimeFileMetadata(
                category = RimeFileCategory.INTERNAL_CACHE_PROTECTED,
                subtitle = if (isDirectory) "Rime 编译缓存目录 · 自动生成" else "Rime 编译产物 · 自动生成",
                canDelete = false,
                hiddenByDefault = true,
            )
        }
        if (!isDirectory && name.endsWith(".gram", ignoreCase = true)) {
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = "Rime 语法模型",
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 4. 其他受保护系统目录与数据目录
        if (isDirectory) {
            if (name in PROTECTED_DIRS) {
                val label = when (name) {
                    "azookey" -> "日语词典与学习数据 · 受保护"
                    "cyime_cells" -> "导入分类词库运行目录 · 受保护"
                    "sync" -> "同步备份目录 · 受保护"
                    else -> "内部运行目录 · 受保护"
                }
                return RimeFileMetadata(
                    category = RimeFileCategory.USER_DATA_PROTECTED,
                    subtitle = label,
                    canDelete = false,
                    hiddenByDefault = true,
                )
            }
            PROTECTED_RESOURCE_DIRS[name]?.let { desc ->
                val protected = name in setOf("cn_dicts", "en_dicts", "opencc", "lua")
                return RimeFileMetadata(
                    category = if (protected) RimeFileCategory.INTERNAL_SYSTEM_PROTECTED else RimeFileCategory.USER_CONFIG,
                    subtitle = desc,
                    canDelete = !protected,
                    hiddenByDefault = false,
                )
            }
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = "配置子目录",
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 5. 核心系统配置（可见但禁止删除）
        when (name) {
            "default.yaml" -> return RimeFileMetadata(
                category = RimeFileCategory.INTERNAL_SYSTEM_PROTECTED,
                subtitle = "Rime 全局默认配置 · 受保护",
                canDelete = false,
                hiddenByDefault = false,
            )
            "xime.yaml" -> return RimeFileMetadata(
                category = RimeFileCategory.INTERNAL_SYSTEM_PROTECTED,
                subtitle = "键盘默认布局配置 · 受保护",
                canDelete = false,
                hiddenByDefault = false,
            )
            "default.custom.yaml" -> return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = "全局自定义补丁（启用方案与候选数）",
                canDelete = false,
                hiddenByDefault = false,
            )
            "xime.custom.yaml" -> return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = "键盘与主题自定义补丁",
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 6. 内部运行数据文件
        if (name in INTERNAL_DATA_FILES) {
            val desc = when (name) {
                "installation.yaml" -> "设备安装标识 · 受保护"
                "user.yaml" -> "上次方案与状态记录 · 受保护"
                "cyime-hidden-candidates.txt" -> "「忘记」已屏蔽候选记录 · 受保护"
                "cyime_en_memory.txt" -> "英文联想记忆 · 受保护"
                "cyime_english_weights.txt" -> "内置英文词频表 · 受保护"
                else -> "内部运行数据 · 受保护"
            }
            return RimeFileMetadata(
                category = RimeFileCategory.USER_DATA_PROTECTED,
                subtitle = desc,
                canDelete = false,
                hiddenByDefault = true,
            )
        }

        // 7. 方案主配置 *.schema.yaml
        if (name.endsWith(".schema.yaml")) {
            val stem = name.removeSuffix(".schema.yaml")
            if (CyimeInputDefaults.isDependency(stem)) {
                return RimeFileMetadata(
                    category = RimeFileCategory.INTERNAL_SYSTEM_PROTECTED,
                    subtitle = "内部编译依赖方案 · 受保护",
                    ownerSchemaId = stem,
                    canDelete = false,
                    hiddenByDefault = true,
                )
            }
            val customName = index.customLayoutNames[stem]
            if (stem.startsWith("custom_pinyin_")) {
                val label = if (customName != null) "自定义布局「$customName」· 主配置" else "自定义布局 · 主配置"
                return RimeFileMetadata(
                    category = RimeFileCategory.USER_CONFIG,
                    subtitle = label,
                    ownerSchemaId = stem,
                    ownerDisplayName = customName,
                    canDelete = true,
                    hiddenByDefault = false,
                )
            }
            val owner = resolveOwnerName(stem, index)
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = if (owner != null) "$owner · 主配置" else "输入方案主配置",
                ownerSchemaId = stem,
                ownerDisplayName = owner,
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 8. 方案用户补丁 *.custom.yaml
        if (name.endsWith(".custom.yaml")) {
            val stem = name.removeSuffix(".custom.yaml")
            val owner = resolveOwnerName(stem, index)
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = if (owner != null) "$owner · 用户补丁" else "方案用户补丁",
                ownerSchemaId = stem.takeIf { it in index.schemaNames },
                ownerDisplayName = owner,
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 9. 词典文件 *.dict.yaml
        if (name.endsWith(".dict.yaml")) {
            val stem = name.removeSuffix(".dict.yaml")
            if (CyimeInputDefaults.isDependency(stem) || stem.startsWith("cyime_aux_") || stem.startsWith("cyime_cn_en")) {
                return RimeFileMetadata(
                    category = RimeFileCategory.INTERNAL_SYSTEM_PROTECTED,
                    subtitle = "内部辅助词典 · 受保护",
                    canDelete = false,
                    hiddenByDefault = true,
                )
            }
            val owners = index.dictOwners[stem].orEmpty()
            val ownerName = owners.take(2).joinToString(" / ").ifEmpty { resolveOwnerName(stem, index) }
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = if (!ownerName.isNullOrEmpty()) "$ownerName · 词典" else "Rime 词典文件",
                ownerDisplayName = ownerName,
                canDelete = true,
                hiddenByDefault = false,
            )
        }

        // 10. 自定义短语文件（含检测多余空格的异常副本，例如 `custom_phrase .txt`）
        if (name.startsWith("custom_phrase") && name.endsWith(".txt")) {
            val baseBeforeExt = name.removeSuffix(".txt")
            val hasTrailingSpace = baseBeforeExt.endsWith(" ")
            val subtitle = when {
                hasTrailingSpace -> "疑似多余空格副本（自定义短语）"
                name == "custom_phrase.txt" -> "自定义短语（全局）"
                name == "custom_phrase_t9.txt" -> "自定义短语（九键）"
                name == "custom_phrase_k14.txt" -> "自定义短语（14键）"
                name.startsWith("custom_phrase_sp_") || name == "custom_phrase_double.txt" -> "自定义短语（双拼）"
                else -> "自定义短语"
            }
            val warning = if (hasTrailingSpace) "文件名扩展名前含空格，非默认短语文件" else null
            return RimeFileMetadata(
                category = RimeFileCategory.USER_CONFIG,
                subtitle = subtitle,
                canDelete = name != "custom_phrase.txt",
                hiddenByDefault = false,
                warning = warning,
            )
        }

        // 11. 其余普通配置文件（符号表、Lua、YAML 等）
        val genericSubtitle = when {
            name.endsWith(".lua") -> "Lua 扩展脚本"
            name.startsWith("symbols") && name.endsWith(".yaml") -> "符号输入表"
            PackageDefaults.isPackageDefaultsFile(name) -> "导入方案包标点配置"
            name.endsWith(".yaml") || name.endsWith(".yml") -> "YAML 配置文件"
            name.endsWith(".txt") -> "文本词表 / 配置"
            else -> "Rime 文件"
        }
        return RimeFileMetadata(
            category = RimeFileCategory.USER_CONFIG,
            subtitle = genericSubtitle,
            canDelete = true,
            hiddenByDefault = false,
        )
    }

    /** 查找某个方案直接关联的文件名集合（用于详情页「查看关联文件」精准跳转与高亮）。 */
    fun relatedFileNames(rimeDir: File, schema: SchemaMeta): Set<String> {
        val result = linkedSetOf<String>()
        val id = schema.schemaId
        val primary = "$id.schema.yaml"
        result.add(primary)
        val custom = "$id.custom.yaml"
        if (File(rimeDir, custom).exists()) result.add(custom)
        readReferencedDict(File(rimeDir, primary))?.let { dict ->
            val dictFile = "$dict.dict.yaml"
            if (File(rimeDir, dictFile).exists()) result.add(dictFile)
        }
        for (dep in schema.dependencies) {
            val depSchema = "$dep.schema.yaml"
            if (File(rimeDir, depSchema).exists()) result.add(depSchema)
            val depDict = "$dep.dict.yaml"
            if (File(rimeDir, depDict).exists()) result.add(depDict)
        }
        if (id.startsWith("custom_pinyin_")) {
            val eng = "${CustomKeyboardLayout.ENGLISH_PREFIX}$id.schema.yaml"
            if (File(rimeDir, eng).exists()) result.add(eng)
        }
        return result
    }

    /** 查找拥有指定 schemaId 的非内置安装包 ID（来自 .manifests/）。 */
    fun findOwningPackageId(context: Context, schemaId: String): String? {
        val manifestDir = SchemaManifestManager.getManifestsDir(context)
        if (!manifestDir.isDirectory) return null
        val target = "$schemaId.schema.yaml"
        return manifestDir.listFiles { f -> f.name.endsWith(".json") }
            ?.firstNotNullOfOrNull { file ->
                runCatching {
                    val m = JSONObject(file.readText())
                    val pkgId = m.optString("schemeId")
                    if (pkgId.isEmpty() || pkgId == SchemaManifestManager.BUILTIN_PACKAGE_ID) return@runCatching null
                    val files = m.optJSONObject("files") ?: return@runCatching null
                    if (files.has(target)) pkgId else null
                }.getOrNull()
            }
    }

    /**
     * 卸载第三方方案包前做共享依赖与用户数据影响分析，明确展示哪些文件会删除、哪些共享文件/个人配置会保留，
     * 以及哪些其他已启用方案依赖了本包中的方案。
     */
    fun analyzePackageUninstallImpact(
        context: Context,
        packageId: String,
        displayName: String,
    ): SchemaUninstallImpact {
        val manifestFile = SchemaManifestManager.getManifestFile(context, packageId)
        val registryFile = SchemaManifestManager.getRegistryFile(context)
        val manifest = if (manifestFile.isFile) runCatching { JSONObject(manifestFile.readText()) }.getOrNull() else null
        val registry = if (registryFile.isFile) runCatching { JSONObject(registryFile.readText()) }.getOrNull() else null
        val regFiles = registry?.optJSONObject("files") ?: JSONObject()
        val pkgFiles = manifest?.optJSONObject("files") ?: JSONObject()

        val toRemove = mutableListOf<String>()
        val sharedKept = mutableListOf<String>()
        val userKept = mutableListOf<String>()
        val pkgSchemaIds = mutableSetOf<String>()

        val keys = pkgFiles.keys()
        while (keys.hasNext()) {
            val name = keys.next() as String
            if (name.endsWith(".schema.yaml") && '/' !in name) {
                pkgSchemaIds.add(name.removeSuffix(".schema.yaml"))
            }
            if (name.endsWith(".custom.yaml") || name.contains(".userdb/") || name == "custom_phrase.txt") {
                userKept.add(name)
                continue
            }
            val entry = regFiles.optJSONObject(name)
            val owners = entry?.optJSONArray("claimedBy")?.let(SchemaManifestManager::jsonArrayToList).orEmpty() - packageId
            val hasHistory = (entry?.optJSONArray("previous")?.length() ?: 0) > 0
            if (owners.isNotEmpty() || hasHistory) {
                sharedKept.add(name)
            } else {
                toRemove.add(name)
            }
        }

        // 检查是否有其他已启用的方案声明依赖了本包中的某个 schemaId
        val enabled = runCatching { SchemaManager.getEnabledSchemas(context).toSet() }.getOrDefault(emptySet())
        val allSchemas = runCatching { SchemaManager.discoverSchemas(context) }.getOrDefault(emptyList())
        val dependentEnabled = allSchemas.filter { schema ->
            schema.schemaId in enabled &&
                schema.schemaId !in pkgSchemaIds &&
                schema.dependencies.any { it in pkgSchemaIds }
        }.map { it.toSchemaInfo().cleanDisplayName }

        return SchemaUninstallImpact(
            packageId = packageId,
            displayName = displayName,
            filesToRemove = toRemove.sorted(),
            sharedFilesKept = sharedKept.sorted(),
            userFilesKept = userKept.sorted(),
            dependentEnabledSchemas = dependentEnabled,
        )
    }

    private fun resolveOwnerName(stem: String, index: RimeFileIndex): String? =
        index.schemaNames[stem]
            ?: index.customLayoutNames[stem]
            ?: ChineseSchemas.displayName(stem, "").takeIf { it.isNotEmpty() }

    private fun readReferencedDict(schemaFile: File): String? {
        if (!schemaFile.isFile) return null
        return runCatching {
            val content = schemaFile.readText()
            Regex("""dictionary\s*:\s*['"]?(\w[\w-]*)['"]?""").find(content)?.groupValues?.getOrNull(1)
        }.getOrNull()
    }
}
