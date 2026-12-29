package com.kingzcheung.xime.settings

import android.content.Context
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.YamlTaggedNode
import org.json.JSONObject
import java.io.File

/**
 * 方案包自带的标点表（包里 default.yaml 的 punctuator 段）：第三方方案用它自己声明的标点，内置方案照旧用 CyIME 的。
 *
 * default.yaml 是所有方案共用的，导入时不许覆盖（[SchemaManager.isProtectedImportName]），否则一个包就能改掉所有内置方案。
 * 但完整的配置包（原版猞猁拼音、雾凇改版……）里的方案写着 `__include: default:/punctuator/half_shape`，
 * 指望读到包里那份；挡掉之后读到的是 CyIME 的 default（default.custom.yaml 把 / 改成了顿号），/ 就成了「、」（#1139）。
 *
 * 做法，全在导入、卸载和部署前做，打字时不读不算：
 * 1. 导入时只抽出包 default.yaml 的 punctuator 段（[extract]），另存成这个包自己的文件 [fileName]，随包的清单装、卸。
 *    带 __include 之类引用的、超过 64 KB 的、读不出来的不存，那个包照旧用 CyIME 的标点，不会把部署搞坏。
 * 2. [sync] 在 `<方案>.custom.yaml` 里写自己的一段（[START]…[END]），让方案的标点表改从那份文件读。
 *    和模糊音、纠错那一段（[SpellingPatches]）分开写、分开判断，那些开关怎么关都不影响这一段。
 *    方案在同一层改了几个符号（`__include` 加几个键）的，那几个键原样带上。
 *    用户自己在 custom.yaml 里整段改了这张表的，以用户的为准；只改其中几个键的，Rime 照样后套用户的。
 *    内容没变不写，不触发重新部署；包卸载了、另存文件没了的，把这一段删掉，不留指向不存在文件的引用。
 *
 * 方案文件一个字不改。只接标点：其他从 default 继承的配置（recognizer、key_binder 等）留给 2.0 配置分层。
 * 以前导入的包没存这份文件，要重新导入一次才用得上。
 */
object PackageDefaults {
    private const val PREFIX = "cyime_pkgdefault_"
    internal const val START = "# BEGIN CYIME PACKAGE PUNCTUATION"
    internal const val END = "# END CYIME PACKAGE PUNCTUATION"
    internal const val MAX_BYTES = 64 * 1024
    private val SHAPES = listOf("full_shape", "half_shape")
    /** 另存的段里不许有的东西：会去读别的文件或节点，可能指向包外、互相引用、找不到。 */
    private val REFERENCE = Regex("__(include|patch|append|merge)\\b|import_preset")

    /** 包 [packageId] 的标点表另存的文件名（rime 目录顶层）。Rime 用去掉 .yaml 的名字引用它。 */
    fun fileName(packageId: String): String = PREFIX + packageId.replace(Regex("[^A-Za-z0-9_]"), "_") + ".yaml"

    internal fun isPackageDefaultsFile(name: String): Boolean =
        '/' !in name && name.startsWith(PREFIX) && name.endsWith(".yaml")

    /** 包 default.yaml 里能另存的部分：只要 punctuator 段，且得自成一体。返回要写的文件内容；不能存时 null。 */
    fun extract(defaultsText: String): String? = inspect(defaultsText).first

    /**
     * 包 default.yaml 里有标点表、却没法用的原因（给导入结果看）；能用或者根本没写标点表时 null。
     * 没写标点表的包（CyIME 专用猞猁包就是）本来就照 CyIME 的标点，不算问题，不提示。
     */
    fun rejectReason(defaultsText: String): String? = inspect(defaultsText).second

    private fun inspect(defaultsText: String): Pair<String?, String?> {
        val section = SchemaManager.topLevelSection(defaultsText.trimStart('\uFEFF'), "punctuator") ?: return null to null
        if (section.toByteArray().size > MAX_BYTES) return null to "标点表超过 64 KB"
        if (REFERENCE.containsMatchIn(section)) return null to "标点表引用了别的配置"
        val table = punctuatorOf(section) ?: return null to "标点表读不出来"
        if (SHAPES.none { table.child(it) is YamlMap }) return null to "标点表里没有 half_shape / full_shape"
        return ("# CyIME 从方案包的 default.yaml 抽出的标点表，只给这个包的方案用；随包卸载。\n" + section.trimEnd() + "\n") to null
    }

    /** 导入结果里的一句：包自带的标点表没用上、为什么、现在用的是什么。 */
    fun rejectNote(reason: String): String = "包里 default.yaml 自带的标点表没有用上（$reason），包里方案的标点照 CyIME 的"

    /** 本轮要写的一个方案：它的标点表改从包 [packageId] 的哪份文件（Rime 名字 [configId]）读，文件内容 [text]。 */
    internal class Source(val packageId: String, val configId: String, val text: String)

    /**
     * 方案 id → 它所属的包另存的标点表。按已安装包的清单找：清单里有 [fileName] 的包，它的根目录方案都归它。
     * 两个包都带同一个方案时以后装的为准（installedAt，同一秒再看清单文件时间）；不同的标点表导入时已经当冲突问过（[conflicts]）。
     * 内置方案集也带着的方案（文件一字不差、两边共用）不算包的，照旧用 CyIME 的标点。
     * 文件不在、读不出、内容不对（[extract] 不过）的跳过：这个方案照旧读 CyIME 的 default。
     */
    internal fun bySchema(context: Context, rimeDir: File): Map<String, Source> {
        val all = SchemaManifestManager.getManifestsDir(context).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
        val builtinSchemas = all.firstOrNull { it.name == "${SchemaManifestManager.BUILTIN_PACKAGE_ID}.json" }
            ?.let { runCatching { JSONObject(it.readText()).optJSONObject("files")?.keys()?.asSequence()?.toSet() }.getOrNull() }
            .orEmpty()
        val manifests = all.filter { it.name != "${SchemaManifestManager.BUILTIN_PACKAGE_ID}.json" }
            .mapNotNull { file -> runCatching { file to JSONObject(file.readText()) }.getOrNull() }
            .sortedWith(compareBy({ it.second.optString("installedAt") }, { it.first.lastModified() }, { it.first.name }))
        val result = linkedMapOf<String, Source>()
        for ((file, manifest) in manifests) {
            val files = manifest.optJSONObject("files") ?: continue
            val names = files.keys().asSequence().toList()
            val defaults = names.firstOrNull(::isPackageDefaultsFile) ?: continue
            val text = runCatching { File(rimeDir, defaults).takeIf { it.isFile }?.readText() }.getOrNull() ?: continue
            // 只认 CyIME 自己抽出来的样子（[extract] 的结果原样）：被改过、混进别的段的不用。
            if (extract(text) != text) continue
            val source = Source(file.name.removeSuffix(".json"), defaults.removeSuffix(".yaml"), text)
            for (name in names) {
                if ('/' in name || !name.endsWith(".schema.yaml") || name in builtinSchemas) continue
                result[name.removeSuffix(".schema.yaml")] = source
            }
        }
        return result
    }

    /**
     * 导入包 [packageId] 前查：它带的方案 [schemaIds] 里，已经有别的包给了不同的标点表的，当成冲突列出来，
     * 和同名文件冲突一起让用户确认，不静默换掉。确认装了以后这个方案用新包的表；卸载新包后改回原来那个包的（[sync]）。
     * 新包没有可用的标点表时不算冲突：那个方案照旧用原来那个包的。
     */
    internal fun conflicts(context: Context, rimeDir: File, packageId: String, defaultsText: String?,
                           schemaIds: Collection<String>): List<FileConflictInfo> {
        val incoming = defaultsText?.let(::extract) ?: return emptyList()
        val current = runCatching { bySchema(context, rimeDir) }.getOrElse { return emptyList() }
        return schemaIds.mapNotNull { id ->
            val source = current[id] ?: return@mapNotNull null
            if (source.packageId == packageId || source.text == incoming) return@mapNotNull null
            FileConflictInfo("$id 的标点表", sha256(source.text), sha256(incoming), listOf(source.packageId))
        }
    }

    /**
     * 以前导入、当时没存标点表的包：存着的压缩包里 default.yaml 有能用的标点表，而且包里有方案确实从 default 继承标点。
     * 方案管理页据此给一次可关闭的提示（重新安装一次就用上）；只读这一个条目，不解压整个包。
     */
    internal fun packagesMissingPunctuation(context: Context, rimeDir: File = SchemaManager.getRimeDir(context)): List<String> {
        val manifests = SchemaManifestManager.getManifestsDir(context).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") && it.name != "${SchemaManifestManager.BUILTIN_PACKAGE_ID}.json" }
        return manifests.sortedBy { it.name }.mapNotNull { file ->
            val packageId = file.name.removeSuffix(".json")
            val names = runCatching { JSONObject(file.readText()).optJSONObject("files")?.keys()?.asSequence()?.toList() }
                .getOrNull() ?: return@mapNotNull null
            if (names.any(::isPackageDefaultsFile)) return@mapNotNull null
            val defaults = SchemaManager.readArchiveDefaults(context, packageId) ?: return@mapNotNull null
            if (extract(defaults) == null) return@mapNotNull null
            val inherits = names.any { name ->
                '/' !in name && name.endsWith(".schema.yaml") && runCatching {
                    punctuationParts(File(rimeDir, name).readText(), defaults, "x").isNotEmpty() }.getOrDefault(false)
            }
            packageId.takeIf { inherits }
        }
    }

    /**
     * 按已安装的包写、删各方案 custom.yaml 里的包标点这一段。导入、卸载之后和部署前调用；没变不写。返回是否改了文件。
     * 读不出清单时什么都不动（不因一次读失败删掉已有的补丁）。
     */
    @Synchronized fun sync(context: Context, rimeDir: File = SchemaManager.getRimeDir(context)): Boolean {
        val sources = runCatching { bySchema(context, rimeDir) }.getOrElse { return false }
        var changed = false
        for ((id, source) in sources) {
            val schema = File(rimeDir, "$id.schema.yaml").takeIf { it.isFile } ?: continue
            val parts = runCatching { punctuationParts(schema.readText(), source.text, source.configId) }.getOrNull() ?: continue
            changed = write(rimeDir, id, parts) || changed
        }
        for (custom in rimeDir.listFiles().orEmpty()) {
            if (!custom.isFile || !custom.name.endsWith(".custom.yaml")) continue
            val id = custom.name.removeSuffix(".custom.yaml")
            if (id in sources) continue
            if (runCatching { custom.readText().contains(START) }.getOrDefault(false)) changed = write(rimeDir, id, emptyList()) || changed
        }
        return changed
    }

    /**
     * 方案 [schemaText] 的标点表原本从 default 取（`__include: default:/punctuator…` 或 `import_preset: default`）、
     * 包的标点表 [defaultsText] 里有对应的表时，补丁把它改从 [configId] 取。方案在同一层自己写的键原样带上。
     * 同一层还有别的引用（__patch 等）、或整张表是方案自己的，不动那一层。
     */
    internal fun punctuationParts(schemaText: String, defaultsText: String, configId: String): List<SpellingPatches.Part> {
        val own = punctuatorOf(schemaText) ?: return emptyList()
        val pkg = punctuatorOf(defaultsText) ?: return emptyList()
        val fromDefault = own.scalar("import_preset") == "default" ||
            own.scalar("__include")?.trimEnd('/') in setOf("default:/punctuator", "default:punctuator")
        val parts = mutableListOf<SpellingPatches.Part>()
        for (shape in SHAPES) {
            if (pkg.child(shape) !is YamlMap) continue
            val siblings: List<Pair<String, YamlNode>> = when (val local = own.child(shape)) {
                null -> if (fromDefault) emptyList() else continue
                is YamlMap -> {
                    val include = local.scalar("__include")
                    if (include != "default:/punctuator/$shape" && include != "default:punctuator/$shape") continue
                    val rest = local.entries.entries.filter { it.key.content != "__include" }.map { it.key.content to it.value }
                    if (rest.any { it.first.startsWith("__") }) continue
                    rest
                }
                else -> continue
            }
            // 方案自己改的键：写成更深一层的补丁键（Rime 在整张表之后套，12-18 rime_deployer 实测）。
            // 不能都塞进带 __include 的那张表里：值是 {commit: …} 这种表时 librime 会把整张表退回 default 的（同日实测）。
            // 键本身带 / 的写不成路径，只能放进那张表：值里有表就不动这一层，照旧。
            val key = "punctuator/$shape"
            val inline = mutableListOf("__include: " + quote("$configId:/punctuator/$shape"))
            val deeper = mutableListOf<SpellingPatches.Part>()
            var representable = true
            for ((name, value) in siblings) {
                val text = flow(value)
                if (text == null) { representable = false; break }
                if ('/' !in name) deeper += SpellingPatches.Part("$key/$name", listOf(quote("$key/$name") + ": " + text))
                else if (hasMap(value)) { representable = false; break }
                else inline += quote(name) + ": " + text
            }
            if (!representable) continue
            parts += SpellingPatches.Part(key, listOf(quote(key) + ": {" + inline.joinToString(", ") + "}"))
            parts += deeper
        }
        val separators = pkg.scalar("digit_separators")
        if (fromDefault && separators != null && own.child("digit_separators") == null) {
            val key = "punctuator/digit_separators"
            parts += SpellingPatches.Part(key, listOf(quote(key) + ": " + quote(separators)))
        }
        return parts
    }

    /**
     * 写这一段。用户在段外自己写了 `punctuator`、同一张表（`punctuator/half_shape`）或同一个键的，那部分不写，以用户的为准；
     * 段外读不出来（不是合法 YAML）时保持原样。只剩空的 `patch:` 时删掉文件（librime 当无效补丁）。
     */
    private fun write(rimeDir: File, id: String, parts: List<SpellingPatches.Part>): Boolean {
        val custom = File(rimeDir, "$id.custom.yaml")
        val original = if (custom.isFile) custom.readText() else ""
        val outside = SpellingPatches.withoutBlock(original, START, END)
        val userKeys = patchKeys(outside) ?: return false
        val wanted = parts.filterNot { part -> userKeys.any { part.key == it || part.key.startsWith("$it/") } }.flatMap { it.lines }
        val updated = SpellingPatches.patch(original, wanted, START, END) ?: return false
        if (updated == original) return false
        if (updated.lineSequence().none { it.isNotBlank() && !it.trimStart().startsWith('#') && it.trim() != "patch:" }) {
            return custom.delete()
        }
        CellDictionaryStore.writeAtomic(custom, updated)
        return true
    }

    /** custom.yaml 的 `patch:` 下的键；空文件、没有 patch 时空集；读不出时 null。 */
    internal fun patchKeys(text: String): Set<String>? {
        if (text.isBlank()) return emptySet()
        val root = runCatching { SchemaManager.yaml.parseToYamlNode(text) }.getOrElse { return null }
        if (root is YamlNull) return emptySet()
        val patch = (root as? YamlMap ?: return null).child("patch") ?: return emptySet()
        if (patch is YamlNull) return emptySet()
        return (patch as? YamlMap)?.entries?.keys?.mapTo(mutableSetOf()) { it.content } ?: null
    }

    private fun punctuatorOf(text: String): YamlMap? = runCatching {
        val section = SchemaManager.topLevelSection(text.trimStart('\uFEFF'), "punctuator") ?: return null
        (SchemaManager.yaml.parseToYamlNode(section) as? YamlMap)?.child("punctuator") as? YamlMap
    }.getOrNull()

    /** 一个值写成一行流式 YAML（方案在同一层自己改的符号带进补丁用）。 */
    private fun flow(node: YamlNode): String? = when (node) {
        is YamlScalar -> quote(node.content)
        is YamlNull -> "null"
        is YamlList -> node.items.map { flow(it) ?: return null }.joinToString(", ", "[", "]")
        is YamlMap -> node.entries.entries.map { (k, v) -> quote(k.content) + ": " + (flow(v) ?: return null) }
            .joinToString(", ", "{", "}")
        is YamlTaggedNode -> flow(node.innerNode)
        else -> null
    }

    private fun hasMap(node: YamlNode): Boolean = when (node) {
        is YamlMap -> true
        is YamlList -> node.items.any(::hasMap)
        is YamlTaggedNode -> hasMap(node.innerNode)
        else -> false
    }

    private fun YamlMap.child(key: String): YamlNode? = entries.entries.firstOrNull { it.key.content == key }?.value
    private fun YamlMap.scalar(key: String): String? = (child(key) as? YamlScalar)?.content?.trim()
    private fun sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
