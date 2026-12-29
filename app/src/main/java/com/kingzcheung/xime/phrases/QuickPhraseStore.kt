package com.kingzcheung.xime.phrases

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.clipboard.ClipboardGroupStore
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.settings.DictEntry
import com.kingzcheung.xime.settings.PersonalDictManager
import com.kingzcheung.xime.settings.PhraseLineBreaks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class QuickPhraseGroup(
    val id: String,
    val name: String,
)

data class QuickPhraseItem(
    val id: String,
    val text: String,
    val code: String = "",
    val groupId: String = QuickPhraseStore.DEFAULT_GROUP_ID,
    val pinned: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class QuickPhraseState(
    val groups: List<QuickPhraseGroup> = listOf(QuickPhraseStore.DEFAULT_GROUP),
    val items: List<QuickPhraseItem> = emptyList(),
    val prefixSuggestEnabled: Boolean = true,
    val closeAfterInsert: Boolean = true,
) {
    fun itemsInGroup(groupId: String): List<QuickPhraseItem> {
        val groupItems = items.filter { it.groupId == groupId }
        val (pinnedItems, normalItems) = groupItems.partition { it.pinned }
        return pinnedItems + normalItems
    }

    fun groupById(groupId: String): QuickPhraseGroup =
        groups.firstOrNull { it.id == groupId } ?: groups.firstOrNull() ?: QuickPhraseStore.DEFAULT_GROUP
}

/** 键盘内嵌编辑框（QuickSendFormArea）正在编辑的常用语草稿类型。 */
sealed interface QuickPhraseDraft {
    data class Phrase(
        val editId: String?,
        val groupId: String,
        val initialText: String = "",
        val initialCode: String = "",
    ) : QuickPhraseDraft

    data class Group(
        val editId: String?,
        val initialName: String = "",
    ) : QuickPhraseDraft
}

/**
 * 独立于剪贴板的常用语存储（filesDir/quick_phrases.json）：
 * - 默认自带「常用」分组，首次点击开箱即用，不混入剪贴板流水、清空剪贴板不影响；
 * - 选填快捷码双向同步至「我的短语」（custom_phrase.txt），中/英/数字键盘均可直接打码触发；
 * - 支持前 3 字符自动联想（数字、英文直接输入、中文上屏后补全剩余部分）；
 * - 完整纳入本地备份与恢复，并支持一键从旧剪贴板分组或「我的短语」迁入。
 */
class QuickPhraseStore internal constructor(
    private val file: File,
    private val appContext: Context? = null,
) {
    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** 同步「我的短语」一次只跑一件，按发起的先后。 */
    private val personalDictLane = Dispatchers.IO.limitedParallelism(1)
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<QuickPhraseState> = _state.asStateFlow()

    @Volatile
    private var activeDraftValue: QuickPhraseDraft? = null

    @Volatile
    private var returnToBoardFlag: Boolean = false

    @Volatile
    var lastGroupId: String = DEFAULT_GROUP_ID

    fun activeDraft(): QuickPhraseDraft? = activeDraftValue

    fun beginDraft(draft: QuickPhraseDraft) {
        activeDraftValue = draft
        returnToBoardFlag = true
    }

    fun clearDraft() {
        activeDraftValue = null
    }

    fun consumeReturnToBoard(): Boolean {
        val value = returnToBoardFlag
        returnToBoardFlag = false
        activeDraftValue = null
        return value
    }

    fun addPhrase(text: String, code: String = "", groupId: String = DEFAULT_GROUP_ID): Result<QuickPhraseItem> {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return Result.failure(IllegalArgumentException("常用语内容不能为空"))
        val cleanCode = normalizeCode(code)
        val created = synchronized(lock) {
            val current = _state.value
            val targetGroup = if (current.groups.any { it.id == groupId }) groupId else current.groups.firstOrNull()?.id ?: DEFAULT_GROUP_ID
            val item = QuickPhraseItem(
                id = newId("p"),
                text = cleanText,
                code = cleanCode,
                groupId = targetGroup,
                pinned = false,
                updatedAt = System.currentTimeMillis(),
            )
            // 新条目放当前分组最前（置顶项之后自然排最前），与常见输入法直觉一致。
            val next = current.copy(items = listOf(item) + current.items)
            persistLocked(next)
            lastGroupId = targetGroup
            item
        }
        if (cleanCode.isNotEmpty()) {
            syncPersonalDictAsync(oldText = null, oldCode = "", newText = created.text, newCode = created.code)
        }
        return Result.success(created)
    }

    fun updatePhrase(id: String, newText: String, newCode: String, newGroupId: String? = null): Result<QuickPhraseItem> {
        val cleanText = newText.trim()
        if (cleanText.isEmpty()) return Result.failure(IllegalArgumentException("常用语内容不能为空"))
        val cleanCode = normalizeCode(newCode)
        var previous: QuickPhraseItem? = null
        val updated = synchronized(lock) {
            val current = _state.value
            val old = current.items.firstOrNull { it.id == id }
                ?: return Result.failure(IllegalArgumentException("未找到该常用语"))
            previous = old
            val targetGroup = newGroupId?.takeIf { gid -> current.groups.any { it.id == gid } } ?: old.groupId
            val nextItem = old.copy(
                text = cleanText,
                code = cleanCode,
                groupId = targetGroup,
                updatedAt = System.currentTimeMillis(),
            )
            val next = current.copy(items = current.items.map { if (it.id == id) nextItem else it })
            persistLocked(next)
            nextItem
        }
        val old = previous
        if (old != null && (old.code != updated.code || old.text != updated.text) &&
            (old.code.isNotEmpty() || updated.code.isNotEmpty())) {
            syncPersonalDictAsync(oldText = old.text, oldCode = old.code, newText = updated.text, newCode = updated.code)
        }
        return Result.success(updated)
    }

    fun deletePhrase(id: String): Boolean {
        val removed = synchronized(lock) {
            val current = _state.value
            val old = current.items.firstOrNull { it.id == id } ?: return false
            val next = current.copy(items = current.items.filterNot { it.id == id })
            persistLocked(next)
            old
        }
        if (removed.code.isNotEmpty()) {
            syncPersonalDictAsync(oldText = removed.text, oldCode = removed.code, newText = null, newCode = "")
        }
        return true
    }

    fun togglePin(id: String): Boolean = synchronized(lock) {
        val current = _state.value
        if (current.items.none { it.id == id }) return false
        val next = current.copy(items = current.items.map { if (it.id == id) it.copy(pinned = !it.pinned) else it })
        persistLocked(next)
        true
    }

    fun moveToGroup(id: String, groupId: String): Boolean = synchronized(lock) {
        val current = _state.value
        if (current.groups.none { it.id == groupId }) return false
        if (current.items.none { it.id == id }) return false
        val next = current.copy(items = current.items.map { if (it.id == id) it.copy(groupId = groupId) else it })
        persistLocked(next)
        true
    }

    fun reorderInGroup(groupId: String, orderedIds: List<String>) = synchronized(lock) {
        val current = _state.value
        val byId = current.items.filter { it.groupId == groupId }.associateBy { it.id }
        if (byId.size <= 1) return
        val reordered = buildList {
            orderedIds.forEach { id -> byId[id]?.let(::add) }
            current.items.filter { it.groupId == groupId && it.id !in orderedIds }.forEach(::add)
        }
        val others = current.items.filterNot { it.groupId == groupId }
        persistLocked(current.copy(items = reordered + others))
    }

    fun groupNameError(name: String, editingId: String? = null): String? {
        val clean = cleanGroupName(name)
        val groups = _state.value.groups
        return when {
            clean.isEmpty() -> "请输入分组名称"
            clean.codePointCount(0, clean.length) > MAX_GROUP_NAME -> "分组名称最多 $MAX_GROUP_NAME 个字"
            groups.any { it.id != editingId && it.name == clean } -> "已经有「$clean」分组"
            else -> null
        }
    }

    fun addGroup(name: String): Result<QuickPhraseGroup> = synchronized(lock) {
        val clean = cleanGroupName(name)
        groupNameError(clean)?.let { return Result.failure(IllegalArgumentException(it)) }
        val group = QuickPhraseGroup(newId("g"), clean)
        val current = _state.value
        persistLocked(current.copy(groups = current.groups + group))
        lastGroupId = group.id
        Result.success(group)
    }

    fun renameGroup(id: String, newName: String): Result<QuickPhraseGroup> = synchronized(lock) {
        if (id == DEFAULT_GROUP_ID) return Result.failure(IllegalArgumentException("默认「常用」分组不可重命名"))
        val clean = cleanGroupName(newName)
        groupNameError(clean, editingId = id)?.let { return Result.failure(IllegalArgumentException(it)) }
        val current = _state.value
        if (current.groups.none { it.id == id }) return Result.failure(IllegalArgumentException("分组不存在"))
        val updated = QuickPhraseGroup(id, clean)
        persistLocked(current.copy(groups = current.groups.map { if (it.id == id) updated else it }))
        Result.success(updated)
    }

    /** 删除分组：组内常用语安全归入默认「常用」分组，不丢用户内容。 */
    fun deleteGroup(id: String): Boolean = synchronized(lock) {
        if (id == DEFAULT_GROUP_ID) return false
        val current = _state.value
        if (current.groups.none { it.id == id }) return false
        val nextGroups = current.groups.filterNot { it.id == id }
        val fallbackId = nextGroups.firstOrNull()?.id ?: DEFAULT_GROUP_ID
        val nextItems = current.items.map { if (it.groupId == id) it.copy(groupId = fallbackId) else it }
        persistLocked(current.copy(groups = nextGroups, items = nextItems))
        if (lastGroupId == id) lastGroupId = fallbackId
        true
    }

    fun setPrefixSuggestEnabled(enabled: Boolean) = synchronized(lock) {
        val current = _state.value
        if (current.prefixSuggestEnabled == enabled) return
        persistLocked(current.copy(prefixSuggestEnabled = enabled))
    }

    fun setCloseAfterInsert(enabled: Boolean) = synchronized(lock) {
        val current = _state.value
        if (current.closeAfterInsert == enabled) return
        persistLocked(current.copy(closeAfterInsert = enabled))
    }

    // ---- 前缀 / 快捷码自动联想（#990 + #1177） ----

    fun hasAnyItems(): Boolean = _state.value.items.isNotEmpty()

    /** 打数字时：先匹配快捷码完全一致，再按「前 3 位数字匹配常用语开头」联想整条（如打 987 出 987654321）。 */
    fun suggestForDigits(typedDigits: String, limit: Int = 6): List<String> {
        if (typedDigits.isEmpty()) return emptyList()
        val current = _state.value
        if (current.items.isEmpty()) return emptyList()
        val ordered = orderedForSuggestion(current)
        val byCode = ordered.filter { it.code == typedDigits && it.text != typedDigits }.map { it.text }
        val byPrefix = if (current.prefixSuggestEnabled && typedDigits.length >= PREFIX_MIN_LENGTH) {
            ordered.filter { it.text.startsWith(typedDigits) && it.text.length > typedDigits.length }.map { it.text }
        } else emptyList()
        return (byCode + byPrefix).distinct().take(limit)
    }

    /** 英文直接输入时：先匹配快捷码，再按前 3 字母匹配单行常用语开头。 */
    fun suggestForEnglish(typed: String, limit: Int = 5): List<String> {
        if (typed.isEmpty()) return emptyList()
        val current = _state.value
        if (current.items.isEmpty()) return emptyList()
        val singleLine = orderedForSuggestion(current).filter { '\n' !in it.text && '\r' !in it.text }
        val byCode = singleLine.filter {
            it.code.isNotEmpty() && it.code.equals(typed, ignoreCase = true) && it.text != typed
        }.map { it.text }
        val byPrefix = if (current.prefixSuggestEnabled && typed.length >= PREFIX_MIN_LENGTH) {
            singleLine.filter {
                it.text.startsWith(typed, ignoreCase = true) && it.text.length > typed.length
            }.map { it.text }
        } else emptyList()
        return (byCode + byPrefix).distinct().take(limit)
    }

    /**
     * 中文上屏后联想：若上文结尾 3 个字以上正好命中某条常用语开头，给出「剩余后半段」，
     * 点一下无缝续写完整条常用语（如已打「987」或「浙江省」→ 候选给出「654321」或「杭州市西湖区」）。
     */
    fun suggestChineseSuffix(contextText: String, limit: Int = 3): List<String> {
        val current = _state.value
        if (!current.prefixSuggestEnabled || current.items.isEmpty() || contextText.length < PREFIX_MIN_LENGTH) {
            return emptyList()
        }
        val ordered = orderedForSuggestion(current)
        val maxPrefix = minOf(contextText.length, 20)
        val out = LinkedHashSet<String>()
        for (len in maxPrefix downTo PREFIX_MIN_LENGTH) {
            val tail = contextText.takeLast(len)
            for (item in ordered) {
                if (item.text.length > len && item.text.startsWith(tail, ignoreCase = true)) {
                    val rest = item.text.substring(len)
                    if (rest.isNotBlank()) out.add(rest)
                    if (out.size >= limit) return out.toList()
                }
            }
        }
        return out.toList()
    }

    private fun orderedForSuggestion(state: QuickPhraseState): List<QuickPhraseItem> {
        val (pinned, normal) = state.items.partition { it.pinned }
        return pinned + normal
    }

    // ---- 迁入与备份 ----

    /** 统计旧剪贴板自定义分组里可迁入的文本条目数。 */
    fun countLegacyClipboardGroupItems(context: Context): Int {
        val groupState = ClipboardGroupStore.getInstance(context).state.value
        if (groupState.groups.isEmpty() || groupState.members.isEmpty()) return 0
        val texts = ClipboardManager.getInstance(context).clipboardItems.value
        return texts.count { !it.sensitive && groupState.groupOf("text:${it.id}") != null }
    }

    /** 一键把旧剪贴板自定义分组里的文本迁入独立常用语（保留分组名、自动去重，不删旧数据）。 */
    fun importFromClipboardGroups(context: Context): Int {
        val groupState = ClipboardGroupStore.getInstance(context).state.value
        if (groupState.groups.isEmpty() || groupState.members.isEmpty()) return 0
        val texts = ClipboardManager.getInstance(context).clipboardItems.value
        var imported = 0
        synchronized(lock) {
            var current = _state.value
            val existingKeys = current.items.mapTo(HashSet()) { it.text to it.groupId }
            val nextGroups = current.groups.toMutableList()
            val nextItems = current.items.toMutableList()
            val groupIdByName = nextGroups.associateBy({ it.name }, { it.id }).toMutableMap()

            for (clip in texts) {
                if (clip.sensitive || clip.text.isBlank()) continue
                val legacyGroup = groupState.groupOf("text:${clip.id}") ?: continue
                val targetName = cleanGroupName(legacyGroup.name).ifEmpty { DEFAULT_GROUP.name }
                val targetId = groupIdByName.getOrPut(targetName) {
                    val created = QuickPhraseGroup(newId("g"), targetName)
                    nextGroups.add(created)
                    created.id
                }
                val cleanText = clip.text.trim()
                if (existingKeys.add(cleanText to targetId)) {
                    nextItems.add(
                        QuickPhraseItem(
                            id = newId("p"),
                            text = cleanText,
                            code = normalizeCode(clip.code),
                            groupId = targetId,
                            pinned = clip.isPinned,
                            updatedAt = clip.timestamp,
                        )
                    )
                    imported++
                }
            }
            if (imported > 0) {
                persistLocked(current.copy(groups = nextGroups, items = nextItems))
            }
        }
        return imported
    }

    /** 一键把设置「我的短语」（custom_phrase.txt）导入常用语面板（保留快捷码、去重）。 */
    fun importFromCustomPhrases(context: Context): Int {
        val entries = PersonalDictManager.loadCustomPhrases(context, null)
        if (entries.isEmpty()) return 0
        var imported = 0
        synchronized(lock) {
            val current = _state.value
            val existing = current.items.mapTo(HashSet()) { it.text to it.code }
            val nextItems = current.items.toMutableList()
            for (entry in entries) {
                val text = PhraseLineBreaks.typed(entry.word).trim()
                val code = normalizeCode(entry.code)
                if (text.isEmpty()) continue
                if (existing.add(text to code)) {
                    nextItems.add(
                        QuickPhraseItem(
                            id = newId("p"),
                            text = text,
                            code = code,
                            groupId = DEFAULT_GROUP_ID,
                            pinned = false,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                    imported++
                }
            }
            if (imported > 0) {
                persistLocked(current.copy(items = nextItems))
            }
        }
        return imported
    }

    fun exportJson(): String = synchronized(lock) { encodeJson(_state.value) }

    fun importJson(json: String, merge: Boolean = true): Int {
        val parsed = decodeJson(json) ?: return 0
        var added = 0
        val toSync = mutableListOf<QuickPhraseItem>()
        synchronized(lock) {
            if (!merge) {
                persistLocked(parsed)
                added = parsed.items.size
                toSync.addAll(parsed.items.filter { it.code.isNotEmpty() })
            } else {
                val current = _state.value
                val nextGroups = current.groups.toMutableList()
                val groupIdByName = nextGroups.associateBy({ it.name }, { it.id }).toMutableMap()
                val importedGroupNameById = parsed.groups.associateBy({ it.id }, { it.name })
                val nextItems = current.items.toMutableList()
                val existing = current.items.mapTo(HashSet()) { Triple(it.text, it.code, it.groupId) }
                for (item in parsed.items) {
                    val gName = importedGroupNameById[item.groupId]?.let(::cleanGroupName)?.ifEmpty { DEFAULT_GROUP.name }
                        ?: DEFAULT_GROUP.name
                    val targetGroupId = groupIdByName.getOrPut(gName) {
                        val g = QuickPhraseGroup(newId("g"), gName)
                        nextGroups.add(g)
                        g.id
                    }
                    if (existing.add(Triple(item.text, item.code, targetGroupId))) {
                        val copy = item.copy(id = newId("p"), groupId = targetGroupId)
                        nextItems.add(copy)
                        if (copy.code.isNotEmpty()) toSync.add(copy)
                        added++
                    }
                }
                if (added > 0 || nextGroups.size != current.groups.size) {
                    persistLocked(current.copy(groups = nextGroups, items = nextItems))
                }
            }
        }
        syncPersonalDictAsync(toSync.map { PersonalDictChange(null, "", it.text, it.code) })
        return added
    }

    // ---- 同步到「我的短语」custom_phrase.txt ----

    /** 一处要同步到「我的短语」的改动：去掉 old（有的话），加上 new（有的话）。 */
    private data class PersonalDictChange(val oldText: String?, val oldCode: String, val newText: String?, val newCode: String)

    private fun syncPersonalDictAsync(oldText: String?, oldCode: String, newText: String?, newCode: String) =
        syncPersonalDictAsync(listOf(PersonalDictChange(oldText, oldCode, newText, newCode)))

    /**
     * 同步到 custom_phrase.txt。走 [PersonalDictManager.editCustomPhrases]（和设置页同一把锁，表读不出来就不写，
     * 不会把读失败当成空表存回去、清掉用户的短语），并且按发起的先后一件一件做：先加后删不会留下删掉的那条。
     * 恢复备份时一批改动只读写、部署一次。
     */
    private fun syncPersonalDictAsync(changes: List<PersonalDictChange>) {
        val ctx = appContext ?: return
        if (changes.isEmpty()) return
        ioScope.launch(personalDictLane) {
            runCatching {
                var changed = false
                PersonalDictManager.editCustomPhrases(ctx, null) { current ->
                    val entries = current.toMutableList()
                    for (c in changes) {
                        if (!c.oldText.isNullOrEmpty() && c.oldCode.isNotEmpty()) {
                            val encodedOld = PhraseLineBreaks.stored(c.oldText)
                            if (entries.removeAll { it.code == c.oldCode && (it.word == c.oldText || it.word == encodedOld) }) changed = true
                        }
                        if (!c.newText.isNullOrEmpty() && c.newCode.isNotEmpty()) {
                            val encodedNew = PhraseLineBreaks.stored(c.newText)
                            if (entries.none { it.code == c.newCode && (it.word == c.newText || it.word == encodedNew) }) {
                                entries.add(DictEntry(encodedNew, c.newCode, null))
                                changed = true
                            }
                        }
                    }
                    if (changed) entries else current
                }
                if (changed) PersonalDictManager.applyCustomPhrases(ctx, null)
            }.onFailure { Log.w(TAG, "sync custom_phrase failed", it) }
        }
    }

    // ---- 磁盘持久化 ----

    private val pendingFile: File get() = File(file.parentFile, "${file.name}.tmp")

    private fun loadFromDisk(): QuickPhraseState {
        if (!file.isFile) {
            // 以前的写法在换名失败时先删掉正式文件再换：那时内容只剩在 .tmp 里。
            return pendingFile.takeIf { it.isFile }
                ?.let { runCatching { decodeJson(it.readText(Charsets.UTF_8)) }.getOrNull() }
                ?: QuickPhraseState()
        }
        val raw = runCatching { file.readText(Charsets.UTF_8) }
        raw.getOrNull()?.let { text -> decodeJson(text)?.let { return it } }
        // 读不出来或格式坏了：原样留一份，免得下一次保存拿空表把用户的常用语盖掉。只留第一次坏掉的那份。
        runCatching { Log.e(TAG, "quick phrases unreadable, kept a copy", raw.exceptionOrNull()) }
        runCatching {
            val kept = File(file.parentFile, "${file.name}.bad")
            if (!kept.exists()) file.copyTo(kept)
        }
        return QuickPhraseState()
    }

    private fun persistLocked(next: QuickPhraseState) {
        _state.value = next
        runCatching {
            file.parentFile?.mkdirs()
            val pending = pendingFile
            try {
                // 先写盘再换名：断电时留下的是旧的或新的一整份，不是半截或空文件。
                pending.outputStream().use { stream ->
                    stream.write(encodeJson(next).toByteArray(Charsets.UTF_8))
                    stream.fd.sync()
                }
                java.nio.file.Files.move(pending.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                pending.delete()
            }
        }.onFailure { Log.e(TAG, "persist quick phrases failed", it) }
    }

    companion object {
        private const val TAG = "QuickPhraseStore"
        const val FILE_NAME = "quick_phrases.json"
        const val DEFAULT_GROUP_ID = "default"
        val DEFAULT_GROUP = QuickPhraseGroup(DEFAULT_GROUP_ID, "常用")
        const val MAX_GROUP_NAME = 10
        const val PREFIX_MIN_LENGTH = 3

        @Volatile
        private var instance: QuickPhraseStore? = null

        fun getInstance(context: Context): QuickPhraseStore = instance ?: synchronized(this) {
            instance ?: QuickPhraseStore(
                File(context.applicationContext.filesDir, FILE_NAME),
                context.applicationContext,
            ).also { instance = it }
        }

        internal fun cleanGroupName(name: String): String = name.filterNot { it.isISOControl() }.trim()

        internal fun normalizeCode(code: String): String =
            code.filterNot { it.isISOControl() || it.isWhitespace() }.take(32)

        private fun newId(prefix: String): String =
            "$prefix-${System.currentTimeMillis().toString(36)}-${UUID.randomUUID().toString().take(6)}"

        internal fun encodeJson(state: QuickPhraseState): String {
            val root = JSONObject()
            root.put("version", 1)
            root.put("prefixSuggestEnabled", state.prefixSuggestEnabled)
            root.put("closeAfterInsert", state.closeAfterInsert)
            root.put("groups", JSONArray().apply {
                state.groups.forEach { g ->
                    put(JSONObject().put("id", g.id).put("name", g.name))
                }
            })
            root.put("items", JSONArray().apply {
                state.items.forEach { item ->
                    put(
                        JSONObject()
                            .put("id", item.id)
                            .put("text", item.text)
                            .put("code", item.code)
                            .put("groupId", item.groupId)
                            .put("pinned", item.pinned)
                            .put("updatedAt", item.updatedAt)
                    )
                }
            })
            return root.toString()
        }

        internal fun decodeJson(raw: String): QuickPhraseState? = runCatching {
            val root = JSONObject(raw)
            val groupsArray = root.optJSONArray("groups") ?: JSONArray()
            val groups = mutableListOf<QuickPhraseGroup>()
            for (i in 0 until groupsArray.length()) {
                val g = groupsArray.optJSONObject(i) ?: continue
                val id = g.optString("id").trim()
                val name = cleanGroupName(g.optString("name"))
                if (id.isNotEmpty() && name.isNotEmpty() && groups.none { it.id == id }) {
                    groups.add(QuickPhraseGroup(id, name))
                }
            }
            if (groups.none { it.id == DEFAULT_GROUP_ID }) {
                groups.add(0, DEFAULT_GROUP)
            }
            val validGroupIds = groups.mapTo(HashSet()) { it.id }
            val itemsArray = root.optJSONArray("items") ?: JSONArray()
            val items = mutableListOf<QuickPhraseItem>()
            for (i in 0 until itemsArray.length()) {
                val obj = itemsArray.optJSONObject(i) ?: continue
                val text = obj.optString("text").trim()
                if (text.isEmpty()) continue
                val id = obj.optString("id").ifBlank { newId("p") }
                val groupId = obj.optString("groupId").takeIf { it in validGroupIds } ?: DEFAULT_GROUP_ID
                items.add(
                    QuickPhraseItem(
                        id = id,
                        text = text,
                        code = normalizeCode(obj.optString("code")),
                        groupId = groupId,
                        pinned = obj.optBoolean("pinned", false),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                    )
                )
            }
            QuickPhraseState(
                groups = groups,
                items = items,
                prefixSuggestEnabled = root.optBoolean("prefixSuggestEnabled", true),
                closeAfterInsert = root.optBoolean("closeAfterInsert", true),
            )
        }.getOrNull()
    }
}
