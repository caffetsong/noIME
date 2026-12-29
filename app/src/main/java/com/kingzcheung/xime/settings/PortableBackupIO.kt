package com.kingzcheung.xime.settings

import android.content.Context
import android.net.Uri
import com.kingzcheung.xime.association.AssociationManager
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import java.io.ByteArrayOutputStream

/** The local picker and WebDAV use the same bounded document and merge path on Dispatchers.IO. */
internal object PortableBackupIO {
    private const val TOO_LARGE = "跨端备份超过 32 MB，请分开导出词库和学习数据"

    fun read(context: Context, uri: Uri): PortableBackup.Plan {
        val input = context.contentResolver.openInputStream(uri) ?: error("无法打开备份")
        val text = input.use {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                require(bytes.size() + n <= PortableBackup.MAX_BYTES) { TOO_LARGE }
                bytes.write(buffer, 0, n)
            }
            bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        return PortableBackup.decode(text)
    }

    data class Export(val bytes: ByteArray, val skipped: Int, val skippedPicks: Int = 0) {
        fun message(success: String) = success + (if (skipped == 0) "" else "，跳过 $skipped 条不兼容的短语") +
            if (skippedPicks == 0) "" else "，跳过 $skippedPicks 条读不出的选词记录"
    }

    suspend fun build(context: Context, includePersonal: Boolean): Export {
        val preferences = SettingsPreferences.getPrefsPublic(context)
        val typing = PortableBackup.Typing(
            SettingsPreferences.isSmartPredictionEnabled(context),
            !SettingsPreferences.isSingleAssociationMode(context),
            preferences.getBoolean(KeyboardInputPreferences.MIXED_INPUT_KEY, false),
            preferences.getBoolean("neighbor_correction", true),
        )
        val cells = mutableListOf<PortableBackup.Cell>()
        val phrases = mutableListOf<PortableBackup.Phrase>()
        var skipped = 0
        if (includePersonal) {
            val store = CellDictionaryManager.store(context)
            val state = store.read()
            var size = 0L
            for (pack in state.installed) {
                if (pack.id.startsWith("builtin_") || pack.count == 0) continue
                val file = store.dictionaryFile(pack.id)
                require(file.length() <= PortableBackup.MAX_BYTES - size) { TOO_LARGE }
                val words = file.useLines { DictionaryExport.fromRimeDictionary(it) }
                require(words.size == pack.count) { "词库条数不符，请检查已导入的词库" }
                val cell = PortableBackup.cell(pack.name, pack.id in state.selected, words)
                size += 2L * cell.rows.toByteArray().size
                require(size <= PortableBackup.MAX_BYTES) { TOO_LARGE }
                cells += cell
            }
            val file = PersonalDictManager.getCustomPhraseFile(context)
            if (file.exists()) {
                require(file.length() <= PortableBackup.MAX_BYTES) { TOO_LARGE }
                PersonalDictManager.parseStableDbEntries(file.readText()).forEach {
                    val phrase = PortableBackup.Phrase(it.code, it.word, it.weight)
                    if (phrase.compatible()) phrases += phrase else skipped++
                }
            }
        }
        val learning = if (includePersonal) AssociationManager.learningData(context).boundedForStorage() else null
        val picks = if (includePersonal) PortableUserDb.export(context) else null
        val document = PortableBackup.encode(typing, phrases, learning, cells, picks?.records.orEmpty(), PortablePreferences.export(context))
        return Export(document.toByteArray(), skipped, picks?.skipped ?: 0)
    }

    suspend fun export(context: Context, uri: Uri, includePersonal: Boolean): String {
        val result = build(context, includePersonal)
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入备份")
        output.use { it.write(result.bytes) }
        return result.message("已导出跨端备份")
    }

    suspend fun merge(context: Context, plan: PortableBackup.Plan): String {
        // All wire data has been validated before showing the confirmation dialog. Keep the local
        // sources of truth (including phrase weights, custom comments and existing disabled packs).
        if (plan.databases.isNotEmpty()) PortableUserDb.merge(context, plan.databases)
        val added = CellDictionaryManager.store(context).mergePortable(plan.cells)
        plan.learning?.let { AssociationManager.importLearningData(context, it, merge = true) }
        if (plan.phrases.isNotEmpty()) {
            val file = PersonalDictManager.getCustomPhraseFile(context)
            val raw = if (file.exists()) file.readText() else ""
            val incoming = plan.phrases.map { PhraseImport.Line(DictEntry(it.Text, it.Code, it.Weight)) }
            val extra = PhraseImport.plan(PersonalDictManager.parseStableDbEntries(raw), incoming).added
            if (extra.isNotEmpty()) {
                if (raw.isEmpty()) PersonalDictManager.saveCustomPhrases(context, entries = extra)
                else CellDictionaryStore.writeAtomic(file, PersonalDictManager.buildStableDbText(raw, extra))
                PersonalDictManager.applyCustomPhrases(context, null)
            }
        }
        if (plan.hasInput || plan.hasDisplay) PortablePreferences.apply(context, plan.typing, plan.changes)
        return "合并完成" + if (added > 0) "，新增 $added 个词库，请到词库管理应用更改" else ""
    }
}
