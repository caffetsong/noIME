package com.kingzcheung.xime.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kingzcheung.xime.settings.ChineseSchemas
import com.kingzcheung.xime.settings.DictEntry
import com.kingzcheung.xime.settings.DoublePinyinScheme
import com.kingzcheung.xime.settings.PersonalDictManager
import com.kingzcheung.xime.settings.PhraseLineBreaks
import com.kingzcheung.xime.settings.PinGroups
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.WordLookup
import com.kingzcheung.xime.settings.WordLookupCore
import com.kingzcheung.xime.rime.RimeConfigHelper
import com.kingzcheung.xime.rime.RimeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class CustomPhraseUiState(
    val entries: List<DictEntry> = emptyList(),
    val filteredEntries: List<DictEntry> = emptyList(),
    val searchQuery: String = "",
    val isLoading: Boolean = true,
    val showAddDialog: Boolean = false,
    val showEditDialog: Boolean = false,
    val editIndex: Int = -1,
    val editWord: String = "",
    val editCode: String = "",
    val editWeight: String = "",
    /** 编辑框里的「固定在第几位」，空＝不固定。 */
    val editPlace: String = "",
    /** 纯汉字短语（如人名）保存时是否同时加入拼音词库，让全拼、简拼与整句都能打出。 */
    val editAddToPinyin: Boolean = true,
    /** 自动注上或用户修改后的拼音读音（空格隔开，如 zhang xiao ming）。 */
    val editPinyin: String = "",
    /** 正在按内置词库自动注音。 */
    val editPinyinLoading: Boolean = false,
    /** 固定的词（长按候选固定的、短语填了第几位的），按编码排。 */
    val pins: List<PinnedWord> = emptyList(),
    /** 设置页列的固定：按输入方式分组，我的短语带出的几条合成一行。 */
    val pinRows: List<PinGroups.Row> = emptyList(),
    /** 当前方案的组名，给「当前方案」筛选用。 */
    val currentPinGroup: String = "",
    /** 从文件导入、导出短语以后的结果（#298）；没导入导出过是 null。 */
    val importMessage: String? = null,
)

/** 一条固定：编码（九键是数字）、词、第几位（0 排第一）。 */
data class PinnedWord(val code: String, val word: String, val place: Int, val schema: String = "")

/** 「固定在第几位」能填的范围，和引擎（candidate_pins.h kMaxPlace）一致。 */
internal const val MAX_PHRASE_PLACE = com.kingzcheung.xime.settings.PhraseImport.MAX_PLACE

/** 编辑框里的位置：1…[MAX_PHRASE_PLACE] 才算，其它（空、0、太大、不是数字）都是不固定。 */
internal fun phrasePlace(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_PHRASE_PLACE }

class CustomPhraseViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    private var schemaId: String? = null
    private var pinyinLookupJob: Job? = null
    private var editPinyinManuallyEdited: Boolean = false

    private val _uiState = MutableStateFlow(CustomPhraseUiState())
    val uiState: StateFlow<CustomPhraseUiState> = _uiState.asStateFlow()

    fun setSchema(id: String?) {
        if (schemaId == id) return
        schemaId = id
        loadEntries()
    }

    /** The phrases every keyboard shares (custom_phrase.txt); saving applies them to all enabled schemas. */
    fun loadShared() {
        schemaId = null
        loadEntries()
    }

    /** 改短语表并把改完的内容显示出来；表读不出、写不进时什么都不改，返回 false。 */
    private suspend fun edit(change: (List<DictEntry>) -> List<DictEntry>): Boolean {
        val updated = try {
            withContext(Dispatchers.IO) { PersonalDictManager.editCustomPhrases(context, schemaId, change) }
        } catch (_: java.io.IOException) {
            _uiState.update { it.copy(importMessage = SAVE_FAILED) }
            return false
        }
        _uiState.update {
            it.copy(entries = updated, filteredEntries = filterEntries(updated, it.searchQuery),
                importMessage = it.importMessage.takeIf { shown -> shown != SAVE_FAILED })
        }
        return true
    }

    /** 让键盘用上刚存的短语；这一步写不进（存储满）时短语已经存好，提示一句，不崩溃。 */
    private suspend fun applyPhrases() {
        try {
            withContext(Dispatchers.IO) { PersonalDictManager.applyCustomPhrases(context, schemaId) }
        } catch (_: java.io.IOException) {
            _uiState.update { it.copy(importMessage = "短语已存上，但还没生效，请检查存储空间后重试") }
        }
    }

    private fun loadEntries() {
        viewModelScope.launch {
            // 从别的标签切回来重读时，原来的列表先留着，不闪一下转圈。
            _uiState.update { it.copy(isLoading = it.entries.isEmpty()) }
            val entries = withContext(Dispatchers.IO) {
                PersonalDictManager.loadCustomPhrases(context, schemaId)
            }
            _uiState.update {
                it.copy(
                    entries = entries,
                    filteredEntries = filterEntries(entries, ""),
                    searchQuery = "",
                    isLoading = false
                )
            }
            loadPins()
        }
    }

    /** 固定的词从引擎读（cyime_pins.txt 由引擎管，长按固定和这里改的是同一份）。读不到就空着。 */
    private suspend fun loadPins() {
        val entries = _uiState.value.entries
        val loaded = withContext(Dispatchers.IO) {
            try {
                if (!RimeConfigHelper.prepareEngine(context)) return@withContext null
                val pins = RimeEngine.getInstance().listPins().map { PinnedWord(it.code, it.text, it.place, it.schema) }
                    .sortedWith(compareBy({ it.code }, { it.place }))
                // 组名用方案文件里的名字（小鹤双拼等），九键、14 键等用内置名，和「语言与方案」页一致。
                val fileNames = runCatching { SchemaManager.discoverSchemas(context).associate { it.schemaId to it.name } }
                    .getOrDefault(emptyMap())
                val name: (String) -> String = { id ->
                    ChineseSchemas.displayName(id, fileNames[id] ?: DoublePinyinScheme.BUILTINS.firstOrNull { it.id == id }?.name ?: id)
                }
                // 只算词对得上固定的短语，导入了几千条短语也不慢。
                val pinnedWords = pins.mapTo(HashSet()) { it.word }
                val phraseCodes = entries.filter { it.word in pinnedWords }.groupBy { it.word }
                    .mapValues { (_, same) -> same.flatMapTo(HashSet()) { PersonalDictManager.phraseTypedCodes(context, it.code) } }
                val rows = PinGroups.rows(pins.map { PinGroups.Pin(it.code, it.word, it.place, it.schema) }, phraseCodes, name)
                Triple(pins, rows, name(SettingsPreferences.getCurrentSchema(context)))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
        } ?: return
        _uiState.update { it.copy(pins = loaded.first, pinRows = loaded.second, currentPinGroup = loaded.third) }
    }

    private fun pinKey(code: String) = code.trim().filterNot { it == ' ' || it == '\'' }

    /** 这条短语现在固定在第几位（按原编码查）；没固定是 null。 */
    private fun placeOf(entry: DictEntry): Int? =
        _uiState.value.pins.firstOrNull { it.word == entry.word && it.code == pinKey(entry.code) }?.place?.takeIf { it > 0 }

    /**
     * 短语的「固定在第几位」：旧的那条（改了或删了）在各键盘编码下的固定先取消，新的有位置就按各键盘编码固定。
     * 没有填过位置的短语不碰引擎。
     */
    private suspend fun applyPlace(old: DictEntry?, new: DictEntry?, place: Int?) {
        val oldPinned = old != null && placeOf(old) != null
        if (!oldPinned && (new == null || place == null)) return
        withContext(Dispatchers.IO) {
            try {
                if (!RimeConfigHelper.prepareEngine(context)) return@withContext
                val engine = RimeEngine.getInstance()
                if (old != null && oldPinned)
                    PersonalDictManager.phraseTypedCodes(context, old.code).forEach { engine.unpinCode(it, old.word) }
                if (new != null && place != null)
                    PersonalDictManager.phraseTypedCodes(context, new.code).forEach { engine.pinCode(it, new.word, place) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {}
        }
        loadPins()
    }

    /** 固定的词那一组里点「取消」：短语合成的一行，几个键盘下的固定一起取消。 */
    fun unpin(row: PinGroups.Row) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    if (RimeConfigHelper.prepareEngine(context)) {
                        val engine = RimeEngine.getInstance()
                        row.pins.forEach { engine.unpinCode(it.code, it.word) }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {}
            }
            loadPins()
        }
    }

    fun addEntry(
        word: String,
        code: String,
        weight: Int? = null,
        place: Int? = null,
        addToPinyin: Boolean = false,
        pinyinReading: String = "",
    ) {
        val trimmedWord = word.trim()
        val trimmedCode = code.trim()
        if (trimmedWord.isEmpty() || trimmedCode.isEmpty()) return
        viewModelScope.launch {
            val entry = DictEntry(PhraseLineBreaks.stored(trimmedWord), trimmedCode, weight)
            if (!edit { it + entry }) return@launch
            applyPhrases()
            applyPlace(null, entry, place)
            if (addToPinyin && WordLookupCore.isPinyinLearnablePhrase(trimmedWord)) {
                val learned = learnPhrase(trimmedWord, pinyinReading)
                _uiState.update {
                    it.copy(importMessage = if (learned) "已保存「$trimmedWord」，全拼、简拼、整句与语音热词均可用"
                        else "已保存短语「$trimmedWord」，但未能写入拼音词库，请检查读音或在「查词」页补充")
                }
            }
        }
    }

    /**
     * 从文件批量导入短语（#298），格式见 [com.kingzcheung.xime.settings.PhraseImport]。已有的不重复加；
     * 文件里给了排序的换成文件里的，给了「固定在第几位」的按各键盘编码固定（已有的短语也补上）。
     */
    fun importPhrases(uri: android.net.Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }.getOrNull()?.let { com.kingzcheung.xime.settings.PhraseImport.parse(com.kingzcheung.xime.settings.PhraseImport.decode(it)) }
            }
            if (result == null) {
                _uiState.update { it.copy(importMessage = "无法打开文件") }
                return@launch
            }
            var plan = com.kingzcheung.xime.settings.PhraseImport.plan(emptyList(), emptyList())
            val saved = edit { current ->
                plan = com.kingzcheung.xime.settings.PhraseImport.plan(current, result.lines)
                current.mapIndexed { i, entry -> plan.updated[i] ?: entry } + plan.added
            }
            if (!saved) return@launch
            if (plan.added.isNotEmpty() || plan.updated.isNotEmpty())
                applyPhrases()
            val pinned = pinAll(plan.pins)
            _uiState.update {
                it.copy(importMessage = com.kingzcheung.xime.settings.PhraseImport.message(
                    plan.added.size, plan.existing, result.skipped, plan.updated.size, pinned, result.badPlaces))
            }
        }
    }

    /** 导出我的短语到文件：每行「短语 Tab 编码 Tab 排序 Tab 固定在第几位」，再导入原样还原。 */
    fun exportPhrases(uri: android.net.Uri) {
        viewModelScope.launch {
            loadPins()
            val entries = _uiState.value.entries
            val pinned = entries.count { placeOf(it) != null }
            val ok = withContext(Dispatchers.IO) {
                val text = com.kingzcheung.xime.settings.PhraseImport.export(entries, ::placeOf)
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
                }.getOrDefault(false)
            }
            _uiState.update {
                it.copy(importMessage = if (!ok) "无法写入文件"
                    else "已导出 ${entries.size} 条短语" + if (pinned > 0) "，其中 $pinned 条固定了位置" else "")
            }
        }
    }

    /**
     * 导入的「固定在第几位」：每条按各键盘打出的编码固定，和编辑框里填第几位一样（已经固定在别的位置的挪过去；
     * 同一编码同一位置只固定一个词，后固定的替换前者）。
     * 返回固定上的条数（引擎没起来是 0）。
     */
    private suspend fun pinAll(pins: List<Pair<DictEntry, Int>>): Int {
        if (pins.isEmpty()) return 0
        val count = withContext(Dispatchers.IO) {
            try {
                if (!RimeConfigHelper.prepareEngine(context)) return@withContext 0
                val engine = RimeEngine.getInstance()
                pins.count { (entry, place) ->
                    PersonalDictManager.phraseTypedCodes(context, entry.code).map { engine.pinCode(it, entry.word, place) }.any { it }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { 0 }
        }
        loadPins()
        return count
    }

    fun updateEntry(
        index: Int,
        word: String,
        code: String,
        weight: Int? = null,
        place: Int? = null,
        addToPinyin: Boolean = false,
        pinyinReading: String = "",
    ) {
        val trimmedWord = word.trim()
        val trimmedCode = code.trim()
        if (trimmedWord.isEmpty() || trimmedCode.isEmpty()) return
        viewModelScope.launch {
            val old = _uiState.value.entries.getOrNull(index) ?: return@launch
            val entry = DictEntry(PhraseLineBreaks.stored(trimmedWord), trimmedCode, weight)
            val saved = edit { current ->
                val at = PersonalDictManager.phrasePosition(current, index, old)
                if (at < 0) current + entry else current.toMutableList().also { it[at] = entry }
            }
            if (!saved) return@launch
            applyPhrases()
            applyPlace(old, entry, place)
            if (addToPinyin && WordLookupCore.isPinyinLearnablePhrase(trimmedWord)) {
                val learned = learnPhrase(trimmedWord, pinyinReading)
                _uiState.update {
                    it.copy(importMessage = if (learned) "已更新「$trimmedWord」并加入拼音词库，全拼、简拼与语音热词均可用"
                        else "已更新短语「$trimmedWord」，但未能写入拼音词库，请检查读音或在「查词」页补充")
                }
            }
        }
    }

    fun deleteEntry(index: Int) {
        viewModelScope.launch {
            val old = _uiState.value.entries.getOrNull(index) ?: return@launch
            val saved = edit { current ->
                val at = PersonalDictManager.phrasePosition(current, index, old)
                current.filterIndexed { i, _ -> i != at }
            }
            if (!saved) return@launch
            applyPhrases()
            applyPlace(old, null, null)
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                filteredEntries = filterEntries(it.entries, query)
            )
        }
    }

    fun clearSearch() {
        setSearchQuery("")
    }

    fun showAddDialog() {
        pinyinLookupJob?.cancel()
        editPinyinManuallyEdited = false
        _uiState.update {
            it.copy(
                showAddDialog = true, editWord = "", editCode = "", editWeight = "", editPlace = "",
                editAddToPinyin = true, editPinyin = "", editPinyinLoading = false, editIndex = -1,
            )
        }
    }

    fun hideAddDialog() {
        pinyinLookupJob?.cancel()
        _uiState.update { it.copy(showAddDialog = false, editPinyinLoading = false) }
    }

    fun showEditDialog() {
        _uiState.update { it.copy(showEditDialog = true) }
    }

    fun hideEditDialog() {
        pinyinLookupJob?.cancel()
        _uiState.update { it.copy(showEditDialog = false, editPinyinLoading = false) }
    }

    fun setEditing(index: Int, entry: DictEntry) {
        pinyinLookupJob?.cancel()
        editPinyinManuallyEdited = false
        _uiState.update { it.copy(
            editIndex = index,
            // 编辑框里是真的换行，存的时候再换成 U+2028。
            editWord = PhraseLineBreaks.typed(entry.word),
            editCode = entry.code,
            editWeight = entry.weight?.toString() ?: "",
            editPlace = placeOf(entry)?.toString() ?: "",
            editAddToPinyin = false,
            editPinyin = "",
            editPinyinLoading = false,
        ) }
    }

    /** 读音空着（还没注好就点了保存）时在这里补注一次；注不出来只存成短语。 */
    private suspend fun learnPhrase(word: String, reading: String): Boolean = withContext(Dispatchers.IO) {
        val known = reading.ifBlank {
            runCatching { WordLookupCore.readingFromRimeDir(SchemaManager.getRimeDir(context), word) }.getOrDefault("")
        }
        known.isNotBlank() && WordLookup.learnPhrase(context, word, known)
    }

    fun setEditWord(word: String) {
        // 换了词，手改过的读音是上一个词的：重新注音，不然「张三」改成「李四」会存成 zhang san。
        if (word.trim() != _uiState.value.editWord.trim()) editPinyinManuallyEdited = false
        _uiState.update { it.copy(editWord = word) }
        if (!editPinyinManuallyEdited && _uiState.value.editAddToPinyin) {
            schedulePinyinAnnotation(word)
        } else if (!WordLookupCore.isPinyinLearnablePhrase(word)) {
            pinyinLookupJob?.cancel()
            _uiState.update { it.copy(editPinyinLoading = false) }
        }
    }

    fun setEditAddToPinyin(enabled: Boolean) {
        _uiState.update { it.copy(editAddToPinyin = enabled) }
        if (!enabled) {
            pinyinLookupJob?.cancel()
            _uiState.update { it.copy(editPinyinLoading = false) }
        } else if (_uiState.value.editPinyin.isBlank()) {
            schedulePinyinAnnotation(_uiState.value.editWord, immediate = true)
        }
    }

    fun setEditPinyin(pinyin: String) {
        pinyinLookupJob?.cancel()
        editPinyinManuallyEdited = true
        _uiState.update { it.copy(editPinyin = pinyin, editPinyinLoading = false) }
    }

    private fun schedulePinyinAnnotation(word: String, immediate: Boolean = false) {
        pinyinLookupJob?.cancel()
        val trimmed = word.trim()
        if (!WordLookupCore.isPinyinLearnablePhrase(trimmed)) {
            _uiState.update { it.copy(editPinyin = "", editPinyinLoading = false) }
            return
        }
        _uiState.update { it.copy(editPinyinLoading = true) }
        pinyinLookupJob = viewModelScope.launch {
            if (!immediate) delay(150)
            val reading = withContext(Dispatchers.IO) {
                runCatching { WordLookupCore.readingFromRimeDir(SchemaManager.getRimeDir(context), trimmed) }.getOrDefault("")
            }
            _uiState.update {
                if (it.editWord.trim() == trimmed && !editPinyinManuallyEdited) {
                    it.copy(editPinyin = reading, editPinyinLoading = false)
                } else {
                    it.copy(editPinyinLoading = false)
                }
            }
        }
    }

    fun setEditCode(code: String) {
        _uiState.update { it.copy(editCode = code) }
    }

    fun setEditWeight(weight: String) {
        _uiState.update { it.copy(editWeight = weight) }
    }

    fun setEditPlace(place: String) {
        _uiState.update { it.copy(editPlace = place.filter(Char::isDigit).take(2)) }
    }

    private companion object {
        const val SAVE_FAILED = "短语没有存上，请重试"
    }

    private fun filterEntries(entries: List<DictEntry>, query: String): List<DictEntry> {
        if (query.isEmpty()) return entries
        val lowerQuery = query.lowercase(Locale.ROOT)
        return entries.filter {
            it.word.contains(query) ||
                it.code.contains(query, ignoreCase = true) ||
                it.code.lowercase(Locale.ROOT).contains(lowerQuery)
        }
    }
}
