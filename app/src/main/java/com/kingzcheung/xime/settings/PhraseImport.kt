package com.kingzcheung.xime.settings

/**
 * 「我的短语」从文件批量导入（#298：Gboard 个人词库里「小米SU7」「Bootloader模式」这类中英混合词，
 * 词库导入收不了，只能一条条手加短语）和导出。
 *
 * 认三种文件：
 * - Gboard 导出的个人词库（第一行 `# Gboard Dictionary`）：每行「快捷码 Tab 词 Tab 语言」，快捷码当编码；
 * - 搜狗、QQ 拼音的自定义短语（`编码,位置=短语`，例如 `dh,1=电话`）：位置当「固定在第几位」；
 * - 其他：每行「短语 Tab 编码 Tab 排序 Tab 固定在第几位」，后两列可不填（和 Rime 的 custom_phrase.txt 前三列一样），
 *   不用 Tab 时用逗号隔开。只填固定位置时排序那一列留空：`短语 Tab 编码 Tab Tab 3`。
 * 编码只收字母（可带空格、隔音符 '），转成小写；没有编码或编码里有别的字符的行跳过，并列出来。自己导出的文件不挑编码。
 * 固定位置只认 1–[MAX_PLACE]，其它数字这条照样导入，只是不固定。
 * [export] 写出的就是第三种，再导入原样还原（排序、固定位置都在）。
 */
object PhraseImport {
    /** 「固定在第几位」最多到这里，和引擎（candidate_pins.h kMaxPlace）一致。 */
    const val MAX_PLACE = 27

    /** 文件里的一条：短语，以及要固定在第几位（null 不固定）。 */
    data class Line(val entry: DictEntry, val place: Int? = null)

    data class Result(val lines: List<Line>, val skipped: List<String>, val badPlaces: Int = 0) {
        val entries: List<DictEntry> get() = lines.map { it.entry }
    }

    private val codePattern = Regex("[a-z][a-z' ]*")

    /** 搜狗、QQ 拼音：`编码,位置=短语`。短语里可以再有逗号、等号。 */
    private val sogouPattern = Regex("([A-Za-z][A-Za-z']*),(\\d+)=(.+)")

    /** 读文件：UTF-8（有没有 BOM 都行）；搜狗导出的是带 BOM 的 UTF-16。 */
    fun decode(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> bytes.toString(Charsets.UTF_8)
    }

    fun parse(text: String): Result {
        val lines = text.removePrefix("﻿").lines().map { it.trimEnd('\r') }
        val gboard = lines.firstOrNull()?.startsWith("# Gboard Dictionary") == true
        val parsed = mutableListOf<Line>()
        val skipped = mutableListOf<String>()
        var badPlaces = 0
        fun place(text: String?): Int? {
            val number = text?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
            if (text?.isNotBlank() == true && (number == null || number !in 1..MAX_PLACE)) badPlaces++
            return number?.takeIf { it in 1..MAX_PLACE }
        }
        // 自己导出的文件：第一行以后全是短语，照原样收回来（#话题#、;-) 这类短语，dz1、34 这类编码）。
        val exported = lines.firstOrNull()?.trim() == EXPORT_HEADER
        var comments = !exported
        for ((number, line) in lines.withIndex()) {
            if (line.isBlank() || exported && number == 0) continue
            // # 是注释，Rime 短语表里写了「# no comment」以后就不是；; 是搜狗短语文件的注释。
            if (line.trim() == PersonalDictManager.NO_COMMENT) { comments = false; continue }
            if (comments && line.startsWith("#") || !exported && line.startsWith(";")) continue
            if (!gboard && '\t' !in line) {
                val sogou = sogouPattern.matchEntire(line.trim())
                if (sogou != null) {
                    val (code, position, word) = sogou.destructured
                    parsed += Line(DictEntry(PhraseLineBreaks.stored(word.trim()), code.lowercase()), place(position))
                    continue
                }
            }
            val cols = if ('\t' in line) line.split('\t') else line.split(',')
            val word = (if (gboard) cols.getOrNull(1) else cols.getOrNull(0))?.trim().orEmpty()
            val written = (if (gboard) cols.getOrNull(0) else cols.getOrNull(1))?.trim().orEmpty()
            val code = if (exported) written else written.lowercase()
            if (word.isEmpty() || code.isEmpty() || !exported && !codePattern.matches(code)) { skipped += line.trim(); continue }
            val weight = if (gboard) null else cols.getOrNull(2)?.trim()?.toIntOrNull()
            parsed += Line(DictEntry(PhraseLineBreaks.stored(word), code.trim(), weight), if (gboard) null else place(cols.getOrNull(3)))
        }
        return Result(parsed, skipped, badPlaces)
    }

    /**
     * 导入要做的事。
     * [added]：新加的短语；[updated]：已有短语（按在 current 里的位置）文件给了不一样的排序，换成文件里的；
     * [pins]：要固定的短语和第几位（新加的、已有的都算，已有的短语再导一次带位置的文件就能补上固定）；
     * [existing]：已经有了、什么也没改的条数。
     */
    data class Plan(
        val added: List<DictEntry>,
        val updated: Map<Int, DictEntry>,
        val pins: List<Pair<DictEntry, Int>>,
        val existing: Int,
    )

    /** 同一个词、同一个编码算同一条：不再加一遍；文件里自己重复的也只加一次，后面那行给的排序、位置为准。 */
    fun plan(current: List<DictEntry>, lines: List<Line>): Plan {
        val index = HashMap<Pair<String, String>, Int>()
        current.forEachIndexed { i, entry -> index.putIfAbsent(entry.word to entry.code, i) }
        val added = mutableListOf<DictEntry>()
        val addedIndex = HashMap<Pair<String, String>, Int>()
        val updated = LinkedHashMap<Int, DictEntry>()
        val pins = LinkedHashMap<Pair<String, String>, Pair<DictEntry, Int>>()
        val touched = HashSet<Int>()
        for (line in lines) {
            val entry = line.entry
            val key = entry.word to entry.code
            val old = index[key]
            when {
                old != null -> {
                    touched += old
                    val now = updated[old] ?: current[old]
                    if (entry.weight != null && entry.weight != now.weight) updated[old] = now.copy(weight = entry.weight)
                }
                key in addedIndex -> {
                    val i = addedIndex.getValue(key)
                    if (entry.weight != null) added[i] = added[i].copy(weight = entry.weight)
                }
                else -> { addedIndex[key] = added.size; added += entry }
            }
            if (line.place != null) pins[key] = entry to line.place
        }
        val pinnedKeys = pins.keys
        val existing = touched.count { it !in updated && (current[it].word to current[it].code) !in pinnedKeys }
        return Plan(added, updated, pins.values.toList(), existing)
    }

    /**
     * 导出：每行「短语 Tab 编码 Tab 排序 Tab 固定在第几位」，没有的留空，和 [parse] 的第三种一样，再导入原样还原。
     * [placeOf] 给出一条短语现在固定在第几位（没固定 null）。
     */
    fun export(entries: List<DictEntry>, placeOf: (DictEntry) -> Int?): String = buildString {
        append(EXPORT_HEADER).append('\n')
        for (entry in entries) {
            val place = placeOf(entry)
            append(entry.word).append('\t').append(entry.code)
            if (entry.weight != null || place != null) append('\t').append(entry.weight?.toString().orEmpty())
            if (place != null) append('\t').append(place)
            append('\n')
        }
    }

    const val EXPORT_HEADER = "# 短语\t编码\t排序\t固定在第几位"

    /** 导入以后显示的一句话；跳过的行列出前 [SHOWN_SKIPPED] 行。 */
    fun message(added: Int, existing: Int, skipped: List<String>, updated: Int = 0, pinned: Int = 0, badPlaces: Int = 0): String = buildString {
        append("已导入 $added 条短语")
        if (updated > 0) append("，$updated 条改了排序")
        if (pinned > 0) append("，固定了 $pinned 条")
        if (existing > 0) append("，$existing 条已经有了")
        if (badPlaces > 0) append("，$badPlaces 条的固定位置不在 1–$MAX_PLACE，没有固定")
        if (skipped.isNotEmpty()) {
            append("，跳过 ${skipped.size} 行（没有编码，或编码不是字母）：")
            append(skipped.take(SHOWN_SKIPPED).joinToString("、"))
            if (skipped.size > SHOWN_SKIPPED) append("…")
        }
    }

    const val SHOWN_SKIPPED = 5
}
