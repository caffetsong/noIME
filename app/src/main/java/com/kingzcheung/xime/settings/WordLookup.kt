package com.kingzcheung.xime.settings

import android.content.Context
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.rime.RimeEngine
import java.io.File

/**
 * 查词页（他 11-30 合并版 + 删掉与新增，12-07「照做」）：一个词在哪些词库、权重多少、学到没有、删了没有，
 * 打它的读音时各个开着的键盘（26 键、双拼、14 键、九键）实际出哪些候选、它排第几。
 * 候选是引擎在临时会话里真打一遍得到的（[RimeEngine.lookupCandidates]），不是照词库权重猜的。
 */
data class LookupKeyboard(val label: String, val schemaId: String, val code: String)

data class LookupCandidate(
    val text: String,
    /** 从 1 数；删掉的词不在候选里，是 null。 */
    val rank: Int?,
    /** 内置词库里的权重；不在内置词库是 null。 */
    val weight: Long?,
    val single: Boolean,
    val builtIn: Boolean,
    val imported: Boolean,
    val phrase: Boolean,
    val learned: Boolean,
    val pinned: Boolean,
    val deleted: Boolean,
)

data class LookupSource(val name: String, val detail: String)

data class WordLookupResult(
    val word: String,
    /** 音节用空格隔开；词库里没有、也拆不出来是空。 */
    val reading: String,
    /** 词库里没有这个词时，读音是按字拼出来的，可以改。 */
    val readingGuessed: Boolean,
    val sources: List<LookupSource>,
    val builtInWeight: Long?,
    val inPhrases: Boolean,
    val learned: Boolean,
    val deleted: Boolean,
    val keyboards: List<LookupKeyboard>,
    /** 和 [keyboards] 一一对应。 */
    val candidates: List<List<LookupCandidate>>,
    /** 已进入拼音词库（内置词库、已应用的导入词库或用户学习词库）；仅在「我的短语」设了简码时为 false。 */
    val inPinyinDict: Boolean = builtInWeight != null || learned,
) {
    /** 词库、我的短语、学到的词里都没有。 */
    val unlisted: Boolean get() = sources.isEmpty() && !learned
    /** 「排第几」那一行：26键 1 · 双拼 1 · 九键 2；没出现的键盘写「—」。 */
    val ranks: String get() = keyboards.indices.joinToString(" · ") { i ->
        "${keyboards[i].label} ${candidates[i].firstOrNull { it.text == word && it.rank != null }?.rank ?: "—"}"
    }
}

/** 不碰 Android 和引擎的部分，单测直接测。 */
internal object WordLookupCore {
    const val CANDIDATE_LIMIT = 20
    const val MAX_PHRASE_PINYIN_CHARS = 12

    /** 2–12 个纯汉字的短语（常见人名、专有名词）可直接联动加入拼音词库，让全拼、简拼、双拼、九键与整句都能打出。 */
    fun isPinyinLearnablePhrase(word: String): Boolean =
        word.trim().isDictionaryHanWord(min = 2, max = MAX_PHRASE_PINYIN_CHARS)

    /**
     * 校验并规范化手动或自动注上的拼音（允许空格、撇号、声调或连写），返回按空格隔开的音节串，无效返回 null。
     * 用户显式写了空格或撇号分隔时严格按分段数校验，防止把少打一字的 `zhang xiao` 错拆成 `zhang xi ao`。
     */
    fun normalizePinyinReading(raw: String, charCount: Int): String? {
        if (charCount <= 0) return null
        val cleaned = TxtCellDictionary.toneless(raw.trim().lowercase())
            .replace('ü', 'v').replace("u:", "v")
        if (cleaned.isEmpty() || !cleaned.all { it in 'a'..'z' || it == ' ' || it == '\'' }) return null
        if (' ' in cleaned || '\'' in cleaned) {
            val parts = cleaned.split(' ', '\'').filter { it.isNotEmpty() }
                .map { if (it == "lue" || it == "nue") it.replace('u', 'v') else it }
            if (parts.size != charCount || !parts.all { it in DoublePinyinScheme.SYLLABLES }) return null
            return parts.joinToString(" ")
        }
        return TxtCellDictionary.syllables(cleaned, charCount)
    }

    /** 按本机内置词库（及生僻字表）给短语自动注音，多音字按常用读音；注不出返回空串。 */
    fun readingFromRimeDir(rimeDir: File, word: String): String {
        val target = word.trim()
        if (!isPinyinLearnablePhrase(target)) return ""
        val annotator = PinyinAnnotation.fromRimeDir(rimeDir) ?: return ""
        val wanted = PinyinAnnotation.wanted(listOf(target))
        val readings = annotator.readings(wanted)
        val missing = wanted.filterTo(HashSet()) { it.codePointLength() == 1 && it !in readings }
        val rare = if (missing.isEmpty()) emptyMap() else annotator.rareReadings(missing)
        return PinyinAnnotation.annotate(target, readings, rare).orEmpty()
    }

    /** 键盘切换按钮上的名字；不是拼音系的键盘（五笔、笔画、注音…）不列。 */
    fun keyboardLabel(scheme: InputScheme, layout: InputLayout): String? {
        val shape = when (layout.kind) {
            LayoutKind.ALPHABETIC, LayoutKind.T9, LayoutKind.MERGED -> layout.displayName
            else -> return null
        }
        return when (scheme) {
            InputScheme.PINYIN -> shape
            InputScheme.DOUBLE_PINYIN -> if (layout.kind == LayoutKind.ALPHABETIC) "双拼" else "双拼$shape"
            else -> null
        }
    }

    /**
     * [reading]（全拼，音节空格隔开）在一个键盘上实际按出来的码：双拼先换成双拼码，九键换数字，14 键换合并键的大写，
     * 自定义合并布局按它的代表字母。和「我的短语」各键盘副本是同一套换算（[PersonalDictManager.keyedPhrases]）。
     */
    fun typedCode(reading: String, keys: PersonalDictManager.PhraseKeys?, doublePinyin: DoublePinyinScheme?,
                  encode: ((String) -> String)?): String? {
        val letters = reading.lowercase().filterNot { it == ' ' || it == '\'' }
        if (letters.isEmpty() || letters.any { it !in 'a'..'z' }) return null
        val spelled = if (doublePinyin == null) letters
            else PersonalDictManager.doublePinyinCodes(doublePinyin, reading).firstOrNull() ?: return null
        return when {
            encode != null -> encode(spelled)
            keys != null -> keys.codes(spelled).firstOrNull()
            else -> spelled
        }
    }

    /** 词库里的读音（权重最高的那个），没有就按字拼（[PinyinAnnotation.annotate]）。 */
    fun reading(word: String, tables: Map<String, DictionaryLookup.TableEntry>): Pair<String, Boolean> {
        tables[word]?.codes?.firstOrNull { it.split(' ').size == word.codePointCount(0, word.length) }?.let { return it to false }
        val pieces = tables.mapNotNull { (text, entry) ->
            entry.codes.firstOrNull { it.split(' ').size == text.codePointCount(0, text.length) }?.let { text to it }
        }.toMap()
        return (PinyinAnnotation.annotate(word, pieces) ?: "") to true
    }

    /**
     * 引擎给的候选行（列同 [RimeEngine.inspectCandidates]：字、注释、类型…）变成页面上的一行行。同一个字只留第一次出现。
     * [word] 删掉了、不在候选里时接在最后，标「删除」、不排位。
     */
    fun candidates(rows: List<Array<String>>, word: String, builtIn: Map<String, DictionaryLookup.TableEntry>,
                   imported: Set<String>, phrases: Set<String>, pinned: Set<String>, hidden: Set<String>): List<LookupCandidate> {
        val seen = HashSet<String>()
        val out = mutableListOf<LookupCandidate>()
        for (row in rows) {
            val text = row.getOrNull(0).orEmpty()
            if (text.isEmpty() || !seen.add(text)) continue
            out += candidate(text, out.size + 1, row.getOrNull(2) == "user_phrase", builtIn, imported, phrases, pinned, hidden)
        }
        if (word in hidden && word !in seen) out += candidate(word, null, false, builtIn, imported, phrases, pinned, hidden)
        return out
    }

    private fun candidate(text: String, rank: Int?, learned: Boolean, builtIn: Map<String, DictionaryLookup.TableEntry>,
                          imported: Set<String>, phrases: Set<String>, pinned: Set<String>, hidden: Set<String>) =
        LookupCandidate(text, rank, builtIn[text]?.weight, text.codePointCount(0, text.length) == 1,
            builtIn = text in builtIn, imported = text in imported, phrase = text in phrases, learned = learned,
            pinned = text in pinned, deleted = text in hidden)
}

object WordLookup {
    private class Imported(val name: String, val applied: Boolean, val file: File)

    /** [readingOverride]：查不到的词，用户改过的读音。 */
    suspend fun load(context: Context, word: String, readingOverride: String? = null): WordLookupResult {
        val target = word.trim()
        val rimeDir = SchemaManager.getRimeDir(context)
        val tables = DictionaryLookup.builtInTables(rimeDir)
        val store = CellDictionaryManager.store(context)
        val state = store.read()
        val imported = state.installed.mapNotNull { entry ->
            runCatching { store.dictionaryFile(entry.id) }.getOrNull()?.let { Imported(entry.name, entry.id in state.applied, it) }
        }
        val phrases = PersonalDictManager.loadCustomPhrases(context, null)

        val pieces = DictionaryLookup.scan(tables, PinyinAnnotation.wanted(listOf(target)))
        val importedHits = imported.filter { DictionaryLookup.codes(it.file, target).isNotEmpty() }
        val (reading, guessed) = readingOverride?.trim()?.takeIf { it.isNotEmpty() }?.let { it to true }
            ?: WordLookupCore.reading(target, pieces).let { (r, g) ->
                if (r.isNotEmpty() || importedHits.isEmpty()) r to g
                else (DictionaryLookup.codes(importedHits.first().file, target).first() to false)
            }

        check(RimeConfigHelper.prepareEngine(context))
        val engine = RimeEngine.getInstance()
        val hidden = (engine.getHiddenCandidates() + engine.getSuppressedCandidates()).toSet()
        val pins = engine.listPins()

        val keyboards = keyboardsForReading(context, reading)
        val rows = keyboards.map { engine.lookupCandidates(it.schemaId, it.code, WordLookupCore.CANDIDATE_LIMIT) }

        val texts = rows.flatten().mapNotNull { it.getOrNull(0)?.takeIf(String::isNotEmpty) }.toSet() + target
        val builtIn = DictionaryLookup.scan(tables, texts)
        val inImported = imported.filter { it.applied }.flatMap { DictionaryLookup.scan(listOf(it.file), texts).keys }.toSet()
        val phraseTexts = phrases.map { it.word }.toSet()

        val candidates = keyboards.mapIndexed { i, keyboard ->
            val pinned = pins.filter { it.code == keyboard.code && (it.schema.isEmpty() || it.schema == keyboard.schemaId) }
                .map { it.text }.toSet()
            WordLookupCore.candidates(rows[i], target, builtIn, inImported, phraseTexts, pinned, hidden)
        }
        val sources = buildList {
            builtIn[target]?.let { add(LookupSource("内置词库", it.weight?.let { w -> "权重 $w" } ?: "有")) }
            importedHits.forEach { add(LookupSource("导入「${it.name}」", if (it.applied) "已开启" else "未开启")) }
            if (target in phraseTexts) add(LookupSource("我的短语", phrases.filter { it.word == target }.joinToString("；") { it.code }))
        }
        val learned = candidates.any { list -> list.any { it.text == target && it.learned } }
        return WordLookupResult(
            word = target, reading = reading, readingGuessed = guessed && builtIn[target] == null,
            sources = sources, builtInWeight = builtIn[target]?.weight, inPhrases = target in phraseTexts,
            learned = learned, deleted = target in hidden, keyboards = keyboards, candidates = candidates,
            inPinyinDict = builtIn[target] != null || importedHits.any { it.applied } || learned,
        )
    }

    internal fun keyboardsForReading(context: Context, reading: String): List<LookupKeyboard> {
        if (reading.isBlank()) return emptyList()
        val keyboards = LinkedHashMap<String, LookupKeyboard>()
        for (schemaId in SchemaManager.getEnabledSchemas(context)) {
            val profile = InputProfiles.describe(schemaId)
            val label = WordLookupCore.keyboardLabel(profile.scheme, profile.layout) ?: continue
            if (label in keyboards) continue
            val doublePinyin = if (profile.scheme != InputScheme.DOUBLE_PINYIN) null
                else DoublePinyinSchemes.find(schemaId) ?: DoublePinyinSchemes.load(context).let { DoublePinyinSchemes.find(schemaId) } ?: continue
            val custom = CustomKeyboardLayouts.forSchema(schemaId)?.takeIf { it.mergedGroups.isNotEmpty() }
            val code = WordLookupCore.typedCode(reading, PersonalDictManager.PhraseKeys.of(schemaId), doublePinyin,
                custom?.let { layout -> layout::encode }) ?: continue
            keyboards[label] = LookupKeyboard(label, schemaId, code)
        }
        return keyboards.values.toList()
    }

    /** 已删除的字词列表：(字词, true=仅九键屏蔽 / false=全部键盘屏蔽)。全部键盘在前，九键在后。 */
    suspend fun deletedEntries(context: Context): List<Pair<String, Boolean>> {
        check(RimeConfigHelper.prepareEngine(context))
        val engine = RimeEngine.getInstance()
        val hidden = engine.getHiddenCandidates()
        val hiddenSet = hidden.toHashSet()
        return hidden.map { it to false } + engine.getSuppressedCandidates().filterNot { it in hiddenSet }.map { it to true }
    }

    /** 「删除」：放进「删掉的候选」名单，所有键盘都不再出。 */
    suspend fun delete(context: Context, word: String): Boolean =
        RimeConfigHelper.prepareEngine(context) && RimeEngine.getInstance().hideCandidateText(word)

    /** 「恢复」：两份旧名单（九键、其他键盘）里都拿出来。 */
    suspend fun restore(context: Context, word: String): Boolean {
        if (!RimeConfigHelper.prepareEngine(context)) return false
        val engine = RimeEngine.getInstance()
        var restored = false
        if (word in engine.getHiddenCandidates()) restored = engine.restoreHiddenCandidate(word) || restored
        if (word in engine.getSuppressedCandidates()) restored = engine.restoreSuppressedCandidate(word) || restored
        return restored
    }

    /**
     * 「添加」查不到的词或「我的短语」联动加入拼音词库：先在每个启用的拼音/双拼键盘上按读音选一次（和打字选词一致，
     * 同时更新九键与各方案用户词库）；若含生僻字致前 300 候选选不到，再按 [reading] 直写用户词库兜底。
     */
    suspend fun learn(context: Context, word: String, keyboards: List<LookupKeyboard>, reading: String? = null): Boolean {
        if (!RimeConfigHelper.prepareEngine(context)) return false
        val engine = RimeEngine.getInstance()
        val normalized = reading?.let { WordLookupCore.normalizePinyinReading(it, word.codePointLength()) }
        var ok = keyboards.map { engine.learnWord(it.schemaId, it.code, word) }.any { it }
        // 兜底写的是现在这个方案的用户词库：只在它本身是这些拼音键盘之一时写，五笔、英文里写了也打不出来。
        if (!ok && normalized != null && runCatching { engine.getCurrentSchema() }.getOrNull() in keyboards.map { it.schemaId }) {
            ok = engine.learn("$word\t$normalized\t1") > 0
        }
        // 学进的是用户词库：要导出它才进得了热词。
        if (ok) com.kingzcheung.xime.service.VoiceUserWords.refreshAsync(context, exportLearned = true)
        return ok
    }

    /** 短语弹窗「同时加入拼音词库」入口：校验读音后把词写进启用拼音/双拼键盘的用户词库，全拼、简拼与整句立刻可用。 */
    suspend fun learnPhrase(context: Context, word: String, rawReading: String): Boolean {
        val target = word.trim()
        if (!WordLookupCore.isPinyinLearnablePhrase(target)) return false
        val normalized = WordLookupCore.normalizePinyinReading(rawReading, target.codePointLength()) ?: return false
        val keyboards = keyboardsForReading(context, normalized)
        return learn(context, target, keyboards, reading = normalized)
    }

    /** 「加入短语」：用词库读音（去空格）加进共用的「我的短语」。 */
    suspend fun addPhrase(context: Context, word: String, reading: String): Boolean {
        val code = reading.filterNot { it == ' ' || it == '\'' }
        if (word.isBlank() || code.isEmpty()) return false
        var added = false
        PersonalDictManager.editCustomPhrases(context) { current ->
            if (current.any { it.word == word && it.code == code }) current
            else { added = true; current + DictEntry(word, code, null) }
        }
        if (added) PersonalDictManager.applyCustomPhrases(context, null)
        return true
    }

    /** 候选榜上点一个词：固定在第一 / 取消固定，只管这个键盘打这串码时。 */
    suspend fun setPinned(context: Context, keyboard: LookupKeyboard, text: String, pinned: Boolean): Boolean {
        if (!RimeConfigHelper.prepareEngine(context)) return false
        val engine = RimeEngine.getInstance()
        return if (pinned) engine.pinCode(keyboard.code, text, 0) else engine.unpinCode(keyboard.code, text)
    }
}
