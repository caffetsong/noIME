package com.kingzcheung.xime.settings

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Per-dictionary whole-table online updates for bundled built-in cell dictionaries
 * (`store/dictionaries/index.json`, published by `scripts/dict/publish_builtin_dicts.py`).
 *
 * Unlike [CellWordUpdates] (capped at 4096 additive rows), each built-in dictionary carries its own
 * monotonically increasing integer [version] and SHA-256 checksum, so an entire base dictionary can
 * add, remove, or re-rank words independently of APK releases.
 */
@Serializable
internal data class CellBuiltinArtifact(
    val path: String,
    val sha256: String,
    val bytes: Int,
    val englishPath: String? = null,
    val englishSha256: String? = null,
    val englishBytes: Int = 0,
)

@Serializable
internal data class CellBuiltinEntry(
    val version: Int,
    val name: String = "",
    val count: Int = 0,
    val android: CellBuiltinArtifact,
)

@Serializable
internal data class CellBuiltinManifest(
    val format: String,
    val dictionaries: Map<String, CellBuiltinEntry>,
)

internal object CellBuiltinUpdates {
    const val INDEX_PATH = "store/dictionaries/index.json"
    const val FORMAT = "cyime.builtin-dicts.v1"
    const val MAX_INDEX_BYTES = 256 * 1024
    const val MAX_DICT_BYTES = 4 * 1024 * 1024
    const val MAX_ENGLISH_BYTES = 256 * 1024

    private val json = Json { ignoreUnknownKeys = true }
    private val idPattern = Regex("builtin_[a-z0-9]+")
    private val shaPattern = Regex("[a-f0-9]{64}")
    private val versionLine = Regex("""(?m)^version:\s*"?([0-9]+)"?\s*$""")
    private val syllablePattern = Regex("[a-z]{1,8}")

    private fun isSafeRelativePath(path: String): Boolean =
        path.isNotEmpty() && !path.startsWith('/') && !path.startsWith('\\') &&
            !path.contains("..") && !path.contains('\\') && path.all { it.code in 0x21..0x7E }

    fun parseManifest(bytes: ByteArray): CellBuiltinManifest {
        require(bytes.size <= MAX_INDEX_BYTES) { "内置词库索引超过 256 KiB" }
        val manifest = json.decodeFromString<CellBuiltinManifest>(bytes.decodeToString(throwOnInvalidSequence = true))
        require(manifest.format == FORMAT) { "不支持的内置词库索引格式" }
        manifest.dictionaries.forEach { (id, entry) ->
            require(idPattern.matches(id)) { "无效的内置词库标识：$id" }
            require(entry.version > 0) { "无效的内置词库版本号：$id" }
            val artifact = entry.android
            require(isSafeRelativePath(artifact.path) && shaPattern.matches(artifact.sha256) &&
                artifact.bytes in 1..MAX_DICT_BYTES) { "内置词库产物描述有误：$id" }
            if (artifact.englishPath != null) {
                require(isSafeRelativePath(artifact.englishPath) &&
                    artifact.englishSha256 != null && shaPattern.matches(artifact.englishSha256) &&
                    artifact.englishBytes in 1..MAX_ENGLISH_BYTES) { "内置英文词表描述有误：$id" }
            }
        }
        return manifest
    }

    /** Extract positive integer `version: "<N>"` from a Rime dict.yaml header; 0 if absent or non-numeric. */
    fun parseVersion(text: String): Int {
        val header = text.substringBefore("\n...\n", missingDelimiterValue = "")
        val match = versionLine.find(header) ?: return 0
        return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: 0
    }

    /** Verify checksum and Rime dictionary table format before touching the local store. */
    fun validateDictionary(id: String, bytes: ByteArray, expectedVersion: Int, expectedSha256: String): String {
        require(idPattern.matches(id)) { "无效词库标识" }
        require(bytes.size in 1..MAX_DICT_BYTES) { "内置词库文件大小超出限制" }
        require(CellDictionaryStore.digest(bytes) == expectedSha256) { "内置词库校验和不一致：$id" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        val sep = text.indexOf("\n...\n")
        require(sep > 0) { "内置词库缺少 Rime 表头" }
        val header = text.substring(0, sep)
        require(header.contains("\nname: cell_$id\n") || header.startsWith("name: cell_$id\n") ||
            header.endsWith("\nname: cell_$id")) { "内置词库表名不匹配：$id" }
        require(parseVersion(text) == expectedVersion) { "内置词库版本号不匹配：$id" }
        val body = text.substring(sep + 5)
        var count = 0
        val seen = HashSet<Pair<String, String>>()
        for (line in body.lineSequence()) {
            if (line.isBlank() || line.startsWith('#')) continue
            val fields = line.split('\t')
            require(fields.size == 3) { "内置词库词条列数错误" }
            val word = fields[0]
            val code = fields[1]
            val weight = fields[2].toIntOrNull()
            require(word.isNotEmpty() && word.length <= 32 && word.none { it.isISOControl() }) { "内置词库词条文字无效" }
            val syllables = code.split(' ')
            require(syllables.size == word.length && syllables.all(syllablePattern::matches)) { "内置词库拼音格式无效：$word" }
            require(weight != null && weight > 0) { "内置词库权重无效：$word" }
            require(seen.add(word to code)) { "内置词库存在重复词条：$word" }
            count++
        }
        require(count > 0) { "内置词库为空" }
        return text
    }

    fun validateEnglish(bytes: ByteArray, expectedSha256: String): List<String> {
        require(bytes.size in 1..MAX_ENGLISH_BYTES) { "内置英文词表大小超出限制" }
        require(CellDictionaryStore.digest(bytes) == expectedSha256) { "内置英文词表校验和不一致" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        val lines = text.lines().filter { it.isNotEmpty() }
        require(lines.isNotEmpty() && lines.all { line -> line.all { c -> c.code in 0x20..0x7E } }) { "内置英文词表格式无效" }
        return lines
    }
}
