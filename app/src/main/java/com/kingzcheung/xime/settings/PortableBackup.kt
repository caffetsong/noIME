package com.kingzcheung.xime.settings

import com.kingzcheung.xime.association.PersonalLearningData
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Desktop schema 1. A phone sends an incremental document, never desktop preference defaults. */
internal object PortableBackup {
    const val MAX_BYTES = 32 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val id = Regex("[a-f0-9]{64}")
    private val pinyin = Regex("[a-z]{1,8}( [a-z]{1,8})*")
    private val letters = Regex("[a-z]{1,32}")

    @Serializable data class Typing(
        val Prediction: Boolean, val Continuous: Boolean, val MixedInput: Boolean, val NeighborCorrection: Boolean,
    )

    @Serializable data class Phrase(val Code: String, val Text: String, val Weight: Int? = null) {
        fun compatible() = letters.matches(Code) && Text.isNotBlank() && Text.length <= 64 &&
            Text.none { it.isISOControl() } && !Text.startsWith('#') && Text == Text.trim()
    }

    @Serializable data class Metadata(
        val Id: String, val Name: String, val Count: Int, val Enabled: Boolean, val Weight: Int, val ContentId: String,
    )

    @Serializable data class Dictionary(val Pack: Metadata, val Original: String, val Edited: String?)

    @Serializable private data class Personal(val learning: String?, val dictionaries: List<Dictionary>, val rime_userdb: List<PortableUserDb>? = null)

    @Serializable private data class Document(
        val schema: Int, val preferences: JsonObject?, val phrases: List<Phrase>,
        val source: String? = null, val typing: Typing? = null, val personal: Personal? = null,
        val shared: JsonObject? = null,
    )

    data class Cell(val name: String, val enabled: Boolean, val count: Int, val rows: String) {
        val hash = CellDictionaryStore.digest(rows.toByteArray())
        // Desktop engines use the pack default for Original. Edited activates per-word weights.
        fun dictionary() = Dictionary(Metadata(hash, name, count, enabled, 100, hash), rows, rows)
    }

    data class Plan(
        val typing: Typing?, val phrases: List<Phrase>, val learning: PersonalLearningData?,
        val cells: List<Cell>, val skipped: Int, val databases: List<PortableUserDb>,
        val changes: PortablePreferences.Changes,
    ) {
        val hasInput get() = typing != null || changes.input.isNotEmpty()
        val hasDisplay get() = changes.display.isNotEmpty()
        val hasPersonal get() = phrases.isNotEmpty() || cells.isNotEmpty() || learning != null || databases.isNotEmpty()

        fun select(input: Boolean, display: Boolean, personal: Boolean) = copy(
            typing = typing.takeIf { input },
            changes = PortablePreferences.Changes(
                if (input) changes.input else JsonObject(emptyMap()),
                if (display) changes.display else JsonObject(emptyMap()),
            ),
            phrases = if (personal) phrases else emptyList(),
            cells = if (personal) cells else emptyList(),
            learning = learning.takeIf { personal },
            databases = if (personal) databases else emptyList(),
        )
    }

    private fun validWord(word: String, code: String, weight: Int) =
        word.isNotBlank() && word.length <= 128 && !word.startsWith('#') && '\uFFFD' !in word &&
            word.none { it.isISOControl() } && code.length <= 512 && pinyin.matches(code) && weight in 0..1_000_000

    private fun checkName(name: String) {
        require(name.isNotBlank() && name.length <= 100 && name.none { it.isISOControl() }) { "词库名称无效" }
    }

    fun cell(name: String, enabled: Boolean, entries: List<DictEntry>): Cell {
        checkName(name)
        require(entries.size in 1..ScelDictionary.MAX_ENTRIES) { "单个词库需包含 1 至 25 万条词" }
        val seen = HashSet<Pair<String, String>>()
        val rows = buildString {
            for (entry in entries) {
                val weight = entry.weight ?: 100
                require(validWord(entry.word, entry.code, weight) && seen.add(entry.word to entry.code)) {
                    "词库中有重复或不兼容的词条，请单独导出"
                }
                append(entry.word).append('\t').append(entry.code).append('\t').append(weight).append('\n')
            }
        }
        return Cell(name, enabled, entries.size, rows)
    }

    private fun unpack(dictionary: Dictionary): Cell? {
        val (pack, original, edited) = dictionary
        checkName(pack.Name)
        require(id.matches(pack.Id) && pack.Count in 1..ScelDictionary.MAX_ENTRIES && pack.Weight in 1..1_000_000) {
            "词库信息无效"
        }
        require(if (edited == null) pack.ContentId.isEmpty() else
            CellDictionaryStore.digest(edited.toByteArray()) == pack.ContentId) { "词库编辑校验失败" }
        val seen = HashSet<Pair<String, String>>()
        var count = 0
        val rows = buildString {
            for (line in (edited ?: original).removeSuffix("\n").removeSuffix("\r").lineSequence()) {
                val parts = line.split('\t', limit = 5)
                require(parts.size == 3 || parts.size == 4 && parts[3] == "off") { "词库行格式无效" }
                val (word, code, value) = parts
                val weight = value.toIntOrNull() ?: error("词频无效")
                require(validWord(word, code, weight) && seen.add(word to code) && seen.size <= pack.Count) {
                    "词条、编码或词频无效"
                }
                if (parts.size == 4) continue
                val effective = if (edited == null || weight == 0) pack.Weight else weight
                append(word).append('\t').append(code).append('\t').append(effective).append('\n')
                count++
            }
        }
        require(seen.size == pack.Count) { "词库条数不符" }
        return if (count == 0) null else Cell(pack.Name, pack.Enabled, count, rows)
    }

    fun decode(text: String): Plan {
        require(text.toByteArray().size <= MAX_BYTES) { "跨端备份超过 32 MB" }
        val doc = try { json.decodeFromString<Document>(text.removePrefix("\uFEFF")) }
        catch (_: IllegalArgumentException) { error("请选择 NoIME 跨端 JSON 备份") }
        val mobile = doc.source in setOf("android", "ios", "harmonyos")
        require(doc.schema == 1 && if (mobile) doc.preferences == null && (doc.source != "android" || doc.typing != null)
            else doc.preferences != null) { "备份版本或字段不兼容" }
        require(doc.phrases.size <= 1000 && doc.phrases.distinctBy { it.Code to it.Text }.size == doc.phrases.size) { "短语重复或超过 1000 条" }
        val phrases = doc.phrases.filter { it.compatible() }
        val packs = doc.personal?.dictionaries.orEmpty()
        require(packs.size <= 1000 && packs.distinctBy { it.Pack.Id }.size == packs.size) { "词库重复或过多" }
        val cells = packs.mapNotNull(::unpack)
        val learning = doc.personal?.learning?.let { PersonalLearningData.decode(it) }
        val snapshots = doc.personal?.rime_userdb.orEmpty()
        val databases = PortableUserDb.validate(snapshots)
        val changes = PortablePreferences.read(if (mobile) doc.shared else doc.preferences, mobile && doc.typing == null)
        val plan = Plan(doc.typing, phrases, learning, cells,
            doc.phrases.size - phrases.size + packs.size - cells.size + snapshots.size - databases.size, databases, changes)
        require(plan.hasInput || plan.hasDisplay || plan.hasPersonal) { "备份中没有本机可合并的内容" }
        return plan
    }

    fun encode(
        typing: Typing, phrases: List<Phrase>, learning: PersonalLearningData?, cells: List<Cell>,
        databases: List<PortableUserDb> = emptyList(), shared: JsonObject? = null,
    ): String {
        require(phrases.size <= 1000 && phrases.all { it.compatible() }) { "跨端短语最多 1000 条，编码限小写字母" }
        val dictionaries = cells.distinctBy { it.hash }.map { it.dictionary() }
        require(dictionaries.size <= 1000) { "跨端词库最多 1000 个" }
        val personal = if (learning != null || cells.isNotEmpty() || databases.isNotEmpty())
            Personal(learning?.encode(), dictionaries, databases.takeIf { it.isNotEmpty() }) else null
        // Explicit null makes pre-merge desktops reject this document before touching their settings.
        return json.encodeToString(Document(1, null, phrases.distinctBy { it.Code to it.Text }, "android", typing, personal, shared)).also {
            require(it.toByteArray().size <= MAX_BYTES) { "跨端备份超过 32 MB，请分开导出词库和学习数据" }
        }
    }
}
