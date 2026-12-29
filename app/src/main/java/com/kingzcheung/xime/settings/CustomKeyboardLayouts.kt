package com.kingzcheung.xime.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf

data class CustomKeyboardLayout(
    val id: String,
    val name: String,
    val rows: List<List<String>>,
    val redVowels: Boolean = false,
    val redMoved: Boolean = true,
    /**
     * 单独调过的按键宽度，单位是 26 键的一格；没有条目时按字母数（单字母 1 格、合并键 2 格）。
     * 只存差异，旧布局和内置排列读出来仍是空的，行为和以前完全一样。
     */
    val widths: Map<String, Float> = emptyMap(),
) {
    /** Precomputed for the per-key preedit path; copies rebuild it with the new rows. */
    val mergedGroups: List<String> = rows.flatten().filter { it.length > 1 }
    /** Four staggered rows of single letters (6/7/6/7, Typewise): a honeycomb, not the ten-unit frame. */
    val honeycomb: Boolean get() = rows.map { it.size } == HONEYCOMB_ROWS
    /** Five rows of single letters (4/6/6/6/4, ClearFlow): 5×6 ortholinear center grid flanked by sidebars. */
    val clearFlow: Boolean get() = rows.map { it.size } == CLEARFLOW_ROWS
    /** Non-QWERTY geometric grids (Typewise honeycomb or ClearFlow 5×6) without a 10/9/7 reference frame. */
    val specialGrid: Boolean get() = honeycomb || clearFlow

    // 功能键只存宽度，不写进字母行，避免改变方案、编码和合并键。
    fun supportsSideKey(key: String) = isSideKey(key) && rows.size == 3
    fun sideWidth(key: String): Float? = if (supportsSideKey(key)) widths[key] else null

    /** 字母区按键的相对宽度。 */
    fun widthOf(key: String): Float = widths[key] ?: key.length.toFloat()
    /**
     * 一排按键按原本的格数（10/9/7）等比缩放后的宽度：调宽一个键，同排其它键按比例让出，
     * 整排仍占原来那么多格。键盘、编辑器和缩略预览共用这一份算法，三者看到的宽窄一致。
     */
    fun rowWidths(row: List<String>): List<Float> {
        val nominal = row.sumOf { it.length }.toFloat().coerceAtLeast(0.001f)
        val total = row.sumOf { widthOf(it).toDouble() }.toFloat().coerceAtLeast(0.001f)
        return row.map { widthOf(it) * nominal / total }
    }
    /** 调宽一个键，按 0.1 格取整并限制在可用的范围；调回默认宽度就删掉条目。 */
    fun withWidth(key: String, width: Float): CustomKeyboardLayout {
        val side = supportsSideKey(key)
        if (!width.isFinite() || (!side && rows.none { key in it })) return this
        val rounded = (width.coerceIn(if (side) MIN_SIDE_WIDTH else MIN_WIDTH, MAX_WIDTH) * 10f).roundToInt() / 10f
        return copy(widths = if (!side && rounded == key.length.toFloat()) widths - key else widths + (key to rounded))
    }

    fun valid(): Boolean {
        if (name.isBlank() || name.length > 32) return false
        if (specialGrid) return (id in BuiltinLetterLayouts.ids || id.matches(Regex("custom_pinyin_[a-f0-9]{32}"))) &&
            rows.flatten().all { it.length == 1 && it[0] in 'a'..'z' } &&
            rows.flatten().joinToString("").toSet() == ('a'..'z').toSet()
        // 内置排列（QWJRTK、Cyletix10、Colemak）是起点，按键可以像自定义布局一样调整（方案由当前排列生成）。
        return (id in BuiltinLetterLayouts.ids || id.matches(Regex("custom_pinyin_[a-f0-9]{32}"))) &&
            rows.map { row -> row.sumOf { it.length } } == (if (hasExtraSlot()) listOf(10, 10, 7) else listOf(10, 9, 7)) &&
            rows.flatten().count { it == EMPTY_SLOT || it == ";" } <= 1 &&
            rows.flatten().all { it == EMPTY_SLOT || it == ";" || it.length in 1..2 && it.all { c -> c in 'a'..'z' } } &&
            rows.flatten().joinToString("").toSet() == (('a'..'z').toSet() + (if (hasSemicolon()) setOf(';') else emptySet()) + (if (EMPTY_SLOT in rows.flatten()) setOf('_') else emptySet()))
    }
    fun representative(c: Char): Char = rows.flatten().firstOrNull { c in it }?.first() ?: c
    fun encode(text: String) = text.map(::representative).joinToString("")
    /** Empty cells are editor-only; typing compacts them without creating a punctuation key. */
    fun typingRows(): List<List<String>> = rows.map { row -> row.filterNot { it == EMPTY_SLOT } }
    fun hasSemicolon() = rows.any { ";" in it }
    private fun hasExtraSlot() = hasSemicolon() || rows.any { EMPTY_SLOT in it }
    fun withSpareSlot(): CustomKeyboardLayout = if (hasExtraSlot() || specialGrid) this else
        copy(rows = rows.mapIndexed { index, row -> if (index == 1) row + EMPTY_SLOT else row })
    fun setSemicolonEnabled(enabled: Boolean): CustomKeyboardLayout {
        val layout = withSpareSlot()
        val newRows = layout.rows.map { row -> row.map {
            if (enabled && it == EMPTY_SLOT) ";" else if (!enabled && it == ";") EMPTY_SLOT else it
        } }
        // 空位和分号是同一格换了个内容，调过的宽度跟着走。
        val newWidths = when {
            enabled -> layout.widths[EMPTY_SLOT]?.let { layout.widths - EMPTY_SLOT + (";" to it) } ?: layout.widths
            else -> layout.widths[";"]?.let { layout.widths - ";" + (EMPTY_SLOT to it) } ?: layout.widths
        }
        return layout.copy(rows = newRows, widths = newWidths)
    }
    private fun referenceRows() = when {
        id == Cyletix10Layout.ID -> Cyletix10Layout.referenceRows
        hasExtraSlot() -> listOf(BASE[0], BASE[1] + ";", BASE[2])
        else -> BASE
    }
    /** Non-QWERTY geometric grids have no QWERTY position to compare with, so no letter counts as moved. */
    fun movedLetters(): Set<Char> = if (specialGrid) emptySet() else rows.zip(referenceRows()).flatMap { (row, original) ->
        row.joinToString("").zip(original).filter { (letter, base) -> letter != base && letter in 'a'..'z' }.map { it.first }
    }.toSet()
    fun isRed(letter: Char): Boolean = letter.lowercaseChar().let {
        it in 'a'..'z' && ((redVowels && it in "aeiou") || (redMoved && it in movedLetters()))
    }
    fun swap(first: String, second: String): CustomKeyboardLayout {
        // Different-size keys cannot cross rows without changing physical row widths.
        val a = rows.indexOfFirst { first in it }; val b = rows.indexOfFirst { second in it }
        if (a < 0 || b < 0 || (a != b && first.length != second.length)) return this
        return copy(rows = rows.map { row -> row.map { when(it) { first -> second; second -> first; else -> it } } })
    }
    fun merge(left: String): CustomKeyboardLayout {
        val rowIndex = rows.indexOfFirst { left in it }
        val row = rows.getOrNull(rowIndex) ?: return this
        val index = row.indexOf(left)
        val right = row.getOrNull(index + 1)
        if (index < 0 || right == null || left.length != 1 || right.length != 1 || left[0] !in 'a'..'z' || right[0] !in 'a'..'z') return this
        val merged = left + right
        // 合并键接过左右两格的宽度，合并后这一片还是原来那么大。
        val width = widthOf(left) + widthOf(right)
        val kept = widths - left - right
        return copy(
            rows = rows.mapIndexed { i, r -> if (i == rowIndex) r.take(index) + merged + r.drop(index + 2) else r },
            widths = if (width == merged.length.toFloat()) kept else kept + (merged to width),
        )
    }
    fun split(key: String): CustomKeyboardLayout {
        if (rows.none { key in it }) return this
        // 拆开的两格平分原来那一格的宽度；默认 2 格的合并键拆完各 1 格。
        val each = widthOf(key) / key.length
        val kept = widths - key
        return copy(
            rows = rows.map { row -> row.flatMap { if (it == key) it.map(Char::toString) else listOf(it) } },
            widths = if (each == 1f) kept else kept + key.map { it.toString() to each },
        )
    }
    /**
     * 这个单字母键在 26 键上占的那一格的字母（和 [gestures] 同一套位置），角标按这一格出；
     * 蜂窝没有对应的 26 键位置，按字母自己。分号键挪进字母区时（Cyletix10），被挤到多出来那一格的字母
     * 拿分号键占掉的那一格，26 个字母各占一格不落空，分号键自己不带角标。不在这个布局里的键、分号键返回 null。
     */
    fun positionLetter(key: String): String? {
        if (specialGrid) return key.takeIf { it.length == 1 && rows.any { row -> key in row } }
        val reference = referenceRows()
        val slots = buildMap<String, Char> {
            rows.forEachIndexed { rowIndex, row ->
                var column = 0
                row.forEach { cell ->
                    reference.getOrNull(rowIndex)?.getOrNull(column)?.let { put(cell, it) }
                    column += if (cell == EMPTY_SLOT) 1 else cell.length
                }
            }
        }
        fun letter(c: String) = c.length == 1 && c[0] in 'a'..'z'
        val slot = slots[key]?.takeIf { letter(key) } ?: return null
        if (slot in 'a'..'z') return slot.toString()
        val stranded = slots.filter { (cell, at) -> letter(cell) && at !in 'a'..'z' }.keys.toList()
        val freed = slots.filter { (cell, at) -> !letter(cell) && at in 'a'..'z' }.values.toList()
        return freed.getOrNull(stranded.indexOf(key))?.toString()
    }
    fun gestures(base: Map<String, KeyGestureConfig>): Map<String, KeyGestureConfig> {
        val result = base.toMutableMap()
        rows.forEachIndexed { rowIndex, row ->
            var column = 0
            row.forEach { key ->
                if (key == EMPTY_SLOT) { column++; return@forEach }
                val source = base[key.first().toString()] ?: KeyGestureConfig()
                // Swipes keep their physical position; non-QWERTY geometric grids have none to keep, so each letter keeps its own.
                val hint = if (specialGrid) source.swipeUp else base[referenceRows()[rowIndex][column].toString()]?.swipeUp
                result[key] = source.copy(
                    tap = GestureDef(label = key, value = key.first().toString()), swipeUp = hint,
                    longPress = if (key.length == 1) source.longPress else mergedLongPress(key, base)
                )
                column += key.length
            }
        }
        return result
    }
    /**
     * 合并键长按气泡：键上每个字母自己的长按项依次排开（we 键是 w W e E ē é ě è ê ë），和单字母键长按出的一样，
     * 带声调的字母、大写都在（用户 11-17：长按合并键只有 w、e 两个拼音字母，声调字母出不来）。
     */
    private fun mergedLongPress(key: String, base: Map<String, KeyGestureConfig>): LongPressConfig =
        LongPressConfig("bubble", key.flatMap { c ->
            base[c.toString()]?.longPress?.values?.takeIf { it.isNotEmpty() }
                ?: listOf(GestureDef(label = c.toString(), value = c.toString()), GestureDef(label = c.uppercase(), value = c.uppercase()))
        }.distinctBy { it.label })
    /** Generate an independent prism; the base dictionary, translator and all other options are reused. */
    fun schema(base: String): String {
        require(valid())
        var text = base.replace("schema_id: rime_ice", "schema_id: $id")
            .replace("name: 雾凇拼音", "name: ${JSONObject.quote(name)}")
        if (rows.flatten().any { it.length == 2 }) {
            val speller = Regex("(?ms)^speller:.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)").find(text)
                ?: error("中文26键缺少拼写器配置")
            check(speller.value.contains("  algebra:")) { "中文26键缺少编码规则" }
            val exact = MergedLetterSpelling(mergedGroups, MergedLetterSpelling.reservedKeys(speller.value))
            // 少见的儿化词（头儿 tour）只给一键一个字母的键盘，合并键上会盖过有人这类常用词，同 14 键。
            val rules = typoRulesAsFuzz(speller.value).replace("abbrev/^[-=](.+)\$/", "abbrev/^-(.+)\$/").replaceFirst("speller:",
                "speller:\n  cyime_exact_letters: \"${exact.aliases}\"")
            // 最长全拼音节六个字母（如 zhuang），同一音节可以混用点按和精确字母。
            val exactRules = exact.derives(0..5).joinToString("") { "    - \"$it\"\n" }
            text = text.replaceRange(speller.range, rules.trimEnd() + "\n" + exactRules + mergedRules() + "\n")
            text = text.replace(Regex("(?m)^  prism:.*$"), "  prism: $id")
            if (!text.contains("  prism: $id")) text = text.replace("translator:\n", "translator:\n  prism: $id\n")
            val letters = "abcdefghijklmnopqrstuvwxyz"
            text = text.replace("cyime_particle_shortcuts:/common\n  alphabet: $letters",
                "cyime_particle_shortcuts:/common\n  alphabet: ${encode(letters)}")
            // 自建合并键全拼不查 26 键纠错棱镜，只跑停顿整句重排（F3），并对齐合并键束宽与学习占比。
            text = text
                .replace(Regex("(?m)^    - cyime_omission[ \\t]*\\n"), "")
                .replace(Regex("(?m)^    - cyime_letter_swap[ \\t]*\\n"), "")
                .replace(Regex("(?m)^cyime_edit_schema:.*\\n"), "")
                .replace(Regex("(?m)^cyime_omission_schema:.*$"), "cyime_omission_schema: \"\"")
                .replace(Regex("(?m)^  sentence_beam: \\d+$"), "  sentence_beam: 16")
                .replace(Regex("(?m)^  learned_evidence_share: [0-9.]+$"), "  learned_evidence_share: 0")
            if (!text.contains("cyime_rare_merged_keys:")) {
                text = text.trimEnd() + "\ncyime_rare_merged_keys: true\n"
            }
            englishSchemaId?.let { text = withLayoutEnglish(text, it) }
            text = refineOnly(text)
        }
        return text
    }

    /**
     * 英文词（雾凇 melt_eng）在这个布局上的拼写表方案（#1005、#730 评论）。合并键点按只送键上第一个字母：io、jk 合并时
     * ok 打出来是 ij、hello 是 helli，雾凇的英文拼写只认原字母，这些词出不来；14 键有自己按合并键编好的英文表。
     * 没有合并键时 null（26 个字母各有一键，只是位置不同，照样对得上）。
     */
    val englishSchemaId: String? get() = if (mergedGroups.isNotEmpty()) ENGLISH_PREFIX + id else null

    /**
     * 只给本布局编英文拼写表、不是输入方式的方案（同 melt_eng 列在依赖里）：词表还是 melt_eng，拼写是雾凇英文的规则
     * 再加本布局的合并键派生（同中文 [mergedRules]），点按的代表字母和长按选的另一个字母都认。
     */
    fun englishSchema(): String? = englishSchemaId?.let { schemaId ->
        "# CyIME 生成：自建布局 ${JSONObject.quote(name)} 的英文词拼写表，改布局时重写，不要手改。\n" +
            "schema:\n  schema_id: $schemaId\n  name: ${JSONObject.quote("$name English")}\n  version: \"1\"\n" +
            "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA\n  delimiter: \" '\"\n" +
            "  algebra:\n    __include: melt_eng.schema:/algebra_rime_ice\n    __append:\n" +
            mergedGroups.joinToString("") { "      - derive/[${it.drop(1)}]/${it[0]}/\n" } +
            "translator:\n  dictionary: melt_eng\n  prism: $schemaId\n"
    }

    /**
     * 主方案里的英文翻译器改查 [prism]，并把它列进依赖让部署编出来。和 14 键英文一样不补全：合并键上几个键
     * 对得上的长词很多（geren 补出 greenland），只给拼全了的词（ij → ok，giid → good）。找不到这两处时原样不动。
     */
    internal fun withLayoutEnglish(text: String, prism: String): String =
        rewireLayoutEnglish(text, prism)
    /**
     * 合并键的拼写规则：每组派生一条，把组里其他字母换成代表字母（键上第一个字母，点按送的就是它），原拼写保留。
     * 点按打出的全是代表字母，和原来整表 xlit 一样；长按气泡选的另一个字母（如 we 键的 e）也照原拼音认，
     * 不会被整表替换掉而解成别的字（xlit 时 wen 出“额”）。
     */
    fun mergedRules(): String = mergedGroups.joinToString("") { "    - derive/[${it.drop(1)}]/${it[0]}/\n" }

    /**
     * 雾凇「自动纠错」那段拼错的写法（hzi → zhi、shou 写成 hsou 再省成 hso）原来是 derive，和打对的同权。26 键上这些写法
     * 不是任何正确的拼音，合并键把组里的字母换成代表字母以后就撞上了：a、s 合并时 hso 成了 hao，haole 第二个是「瘦了」，
     * haolea 首选「瘦了啊」，纠错全关也一样（11-30 群友报的 18 键）。合并键布局上把这段改成 fuzz：拼错的照样打得出，
     * 排在打对的后面，同 14 键容错拼写降权。找不到这段的开头（abbrev 大写转小写那条）时原样不动。
     */
    internal fun typoRulesAsFuzz(speller: String): String {
        val at = speller.indexOf(TYPO_RULES_AFTER)
        if (at < 0) return speller
        val end = speller.indexOf('\n', at).let { if (it < 0) speller.length else it }
        return speller.substring(0, end) + speller.substring(end).replace(Regex("(?m)^(\\s*)- derive/"), "\$1- fuzz/")
    }

    companion object {
        /**
         * 合并键布局停一下只整理（整句重排、单打一个词看前文），不补漏键、打反：26 键的纠错索引按每键一个字母编，
         * 合并键送的是代表字母，对不上。补查方案写成空名，引擎就只整理（同 14 键双拼，见 pauseRefines）。
         */
        internal fun refineOnly(text: String): String {
            val rest = text.replace(Regex("(?m)^cyime_edit_schema:.*\\r?\\n"), "")
            val line = Regex("(?m)^cyime_omission_schema:[^\\r\\n]*")
            return if (line.containsMatchIn(rest)) rest.replace(line, "cyime_omission_schema: \"\"")
                else rest.trimEnd() + "\n\ncyime_omission_schema: \"\"\n"
        }

        const val EMPTY_SLOT = "_"
        /** 自建合并键布局的英文拼写表方案名前缀（[englishSchemaId]），只给部署编表用，不在方案列表里。 */
        const val ENGLISH_PREFIX = "cyime_layout_eng_"

        /**
         * 主方案（全拼或双拼自建合并键布局）里的英文翻译器改查 [prism]，并把它列进依赖让部署编出来（F8）。
         */
        internal fun rewireLayoutEnglish(text: String, prism: String): String {
            val section = Regex("(?ms)^melt_eng:[ \\t]*\\r?\\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)")
            val block = section.find(text) ?: return text
            if (!Regex("(?m)^  dependencies:[ \\t]*\\r?\\n").containsMatchIn(text)) return text
            val body = block.value.substringAfter('\n').replace(Regex("(?m)^  (?:prism|enable_completion):.*\\r?\\n"), "")
            val rewired = text.replaceRange(block.range,
                "melt_eng:\n  prism: $prism\n  enable_completion: false\n$body")
            if (Regex("(?m)^    - ${Regex.escape(prism)}[ \\t]*\\r?$").containsMatchIn(rewired)) return rewired
            return rewired.replaceFirst(Regex("(?m)^  dependencies:[ \\t]*\\r?\\n"), "  dependencies:\n    - $prism\n")
        }
        const val SHIFT = "@shift"
        const val DELETE = "@delete"
        const val MIN_SIDE_WIDTH = 0.8f
        fun isSideKey(key: String) = key == SHIFT || key == DELETE
        /** 雾凇方案「v u 转换」的最后一条；它后面到拼写器结束都是「自动纠错」的拼错写法。 */
        internal const val TYPO_RULES_AFTER = "- abbrev/^(.*[A-Z].*)\$/\\L\$1/"
        /** 单键可调的最窄/最宽格数；再宽会挤压同排其它键的可点区域。 */
        const val MIN_WIDTH = 0.5f
        const val MAX_WIDTH = 3f
        /** 1.15.19 及以前生成的整表替换规则（字母表 → 代表字母），初始化时换成 [mergedRules]。 */
        fun legacyRule(layout: CustomKeyboardLayout) = "    - xlit/abcdefghijklmnopqrstuvwxyz/${layout.encode("abcdefghijklmnopqrstuvwxyz")}/\n"
        val HONEYCOMB_ROWS = listOf(6, 7, 6, 7)
        val CLEARFLOW_ROWS = listOf(4, 6, 6, 6, 4)
        val BASE = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        fun fresh() = CustomKeyboardLayout("custom_pinyin_" + UUID.randomUUID().toString().replace("-", ""), "我的布局", BASE.map { it.map(Char::toString) })
    }
}

/** User-owned layouts. A deleted sample is never seeded again; no personal dictionaries are deleted. */
object CustomKeyboardLayouts {
    const val REVISION = "custom_keyboard_layout_revision"
    const val STATUS = "custom_keyboard_layout_status"
    private var cached: List<CustomKeyboardLayout> by mutableStateOf(emptyList())
    internal val saved: List<CustomKeyboardLayout> get() = cached
    fun find(id: String) = cached.firstOrNull { it.id == id } ?: BuiltinLetterLayouts.find(id)
    /** 方案用的自建布局：布局自己的拼音方案，或双拼在这个布局上的版本（见 DoublePinyinSchemes.isOnLayout）。 */
    fun forSchema(id: String) = find(id) ?: DoublePinyinSchemes.layoutOf(id)?.let { cached.firstOrNull { layout -> layout.id == it } }
    fun isCustom(id: String) = id in BuiltinLetterLayouts.ids || id.startsWith("custom_pinyin_")
    internal fun parseJson(text: String): List<CustomKeyboardLayout> {
        val array = JSONArray(text)
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            val version = o.optInt("formatVersion", 1)
            val savedRows = o.getString("rows").split('/').map { it.split(',') }
            val migratedRows = if (version < 2 && savedRows.getOrNull(1)?.lastOrNull() == ";")
                savedRows.mapIndexed { index, row -> if (index == 1) row.dropLast(1) + CustomKeyboardLayout.EMPTY_SLOT else row }
            else savedRows
            // 版本 3 才有键宽；旧布局按字母数占位，读出来和以前一样。
            val widths = if (version >= 3) {
                val cells = migratedRows.flatten()
                val saved = o.optJSONObject("widths")
                buildMap {
                    saved?.keys()?.forEach { key ->
                        val width = saved.optDouble(key).toFloat()
                        if (width.isFinite() && width > 0f) {
                            val side = migratedRows.size == 3 && CustomKeyboardLayout.isSideKey(key)
                            if (side || key in cells) {
                                val min = if (side) CustomKeyboardLayout.MIN_SIDE_WIDTH else CustomKeyboardLayout.MIN_WIDTH
                                put(key, width.coerceIn(min, CustomKeyboardLayout.MAX_WIDTH))
                            }
                        }
                    }
                }
            } else emptyMap()
            CustomKeyboardLayout(o.getString("id"), o.getString("name"),
                migratedRows, o.optBoolean("redVowels"), o.optBoolean("redMoved", true), widths)
        }.also { list -> require(list.all { it.valid() } && list.map { it.id }.distinct().size == list.size) }
    }

    @Synchronized fun load(context: Context): List<CustomKeyboardLayout> {
        val file = File(context.filesDir, "custom-keyboard-layouts.json")
        if (!file.exists()) {
            cached = emptyList()
            persist(context, cached)
        } else {
            cached = parseJson(file.readText())
        }
        return cached
    }
    private fun persist(context: Context, layouts: List<CustomKeyboardLayout>) {
        val array = JSONArray()
        layouts.forEach { layout -> array.put(JSONObject().put("formatVersion", 3).put("id", layout.id).put("name", layout.name)
            .put("rows", layout.rows.joinToString("/") { it.joinToString(",") }).put("redVowels", layout.redVowels)
            .put("redMoved", layout.redMoved)
            .put("widths", JSONObject().apply { layout.widths.forEach { (key, width) -> put(key, width.toDouble()) } })) }
        writeAtomically(File(context.filesDir, "custom-keyboard-layouts.json"), array.toString())
    }
    /** 布局的英文拼写表方案（[CustomKeyboardLayout.englishSchema]）；拆回没有合并键时删掉旧的。内容没变不重写。 */
    private fun writeEnglishSchema(dir: File, layout: CustomKeyboardLayout) {
        val file = File(dir, "${CustomKeyboardLayout.ENGLISH_PREFIX}${layout.id}.schema.yaml")
        val text = layout.englishSchema() ?: run { file.delete(); return }
        if (file.takeIf { it.isFile }?.readText() != text) writeAtomically(file, text)
    }

    private fun writeAtomically(file: File, content: String) {
        val pending = File(file.parentFile, file.name + ".pending")
        try {
            pending.outputStream().use { stream -> stream.write(content.toByteArray()); stream.fd.sync() }
            java.nio.file.Files.move(pending.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { pending.delete() }
    }

    fun save(context: Context, layout: CustomKeyboardLayout) {
        require(layout.valid()) { "布局必须完整包含26个字母，名称为1至32字" }
        // Never call schema migration while holding the layout lock: migration loads layouts too.
        synchronized(this) {
            val old = load(context)
            require(old.none { it.id != layout.id && it.name == layout.name }) { "已有同名方案" }
            val updated = if (old.any { it.id == layout.id }) old.map { if (it.id == layout.id) layout else it } else old + layout
            val dir = SchemaManager.getRimeDir(context)
            val base = File(dir, "rime_ice.schema.yaml")
            check(base.isFile) { "请先完成中文26键部署" }
            val schema = File(dir, "${layout.id}.schema.yaml")
            val previous = schema.takeIf { it.isFile }?.readText()
            try {
                writeEnglishSchema(dir, layout)
                writeAtomically(schema, layout.schema(base.readText()))
                persist(context, updated)
            } catch (e: Exception) {
                if (previous == null) schema.delete() else writeAtomically(schema, previous)
                throw e
            }
            cached = updated
        }
        // 双拼在合并键布局上的版本跟着这个布局的合并键重写，启用方案时一起提供。
        DoublePinyinSchemes.syncLayouts(context)
        SchemaManager.setEnabledSchemas(context, (SchemaManager.getEnabledSchemas(context) + layout.id).distinct())
        notifyChanged(context)
    }

    /**
     * The schema a layout should have now. Layout schemas are copies of 中文26键 (rime_ice) with their own ID,
     * name and key order, so they are generated again from the current rime_ice instead of staying a snapshot of
     * the version they were made from. A saved layout uses its rows; a built-in arrangement nobody adjusted keeps
     * the ID and name its file has. Null when rime_ice is not CyIME's own (a market version stays its own).
     */
    internal fun refreshedSchema(base: String, current: String, saved: CustomKeyboardLayout?): String? {
        if (!base.contains("schema_id: rime_ice") || !base.contains("cyime_neighbor_correction: true")) return null
        val text = saved?.takeIf { it.valid() }?.schema(base) ?: run {
            if (saved != null || !base.contains("name: 雾凇拼音")) return null
            val id = Regex("(?m)^  schema_id: (\\S+)").find(current)?.groupValues?.get(1) ?: return null
            val name = Regex("(?m)^  name: (.+)$").find(current)?.groupValues?.get(1) ?: return null
            base.replace("schema_id: rime_ice", "schema_id: $id").replace("name: 雾凇拼音", "name: $name")
        }
        return EnglishCandidatePolicy.install(text)
    }

    /** Bring every layout schema up to the current rime_ice; the previous file is backed up once. */
    fun followBaseSchema(context: Context) {
        synchronized(this) {
            val dir = SchemaManager.getRimeDir(context)
            val base = File(dir, "rime_ice.schema.yaml").takeIf { it.isFile }?.readText() ?: return
            val saved = load(context).associateBy { it.id }
            for (id in BuiltinLetterLayouts.ids + saved.keys) {
                val file = File(dir, "$id.schema.yaml")
                if (!file.isFile) continue
                // 主方案下面会改查这张英文拼写表，先写好（升级上来的布局也补上，#1005）。
                saved[id]?.takeIf { it.valid() }?.let { writeEnglishSchema(dir, it) }
                val old = file.readText()
                val updated = refreshedSchema(base, old, saved[id]) ?: continue
                if (updated == old) continue
                val backup = File(context.filesDir, "rime-upgrade-backups/layout-base/${file.name}")
                if (!backup.exists()) { backup.parentFile!!.mkdirs(); writeAtomically(backup, old) }
                writeAtomically(file, updated)
            }
        }
    }

    /** Upgrade translator flags and the shared candidate policy; keep user key order and dictionaries. */
    fun enableMeasuredCorrection(context: Context) = synchronized(this) {
        val dir = SchemaManager.getRimeDir(context)
        for (layout in load(context)) {
            val file = File(dir, "${layout.id}.schema.yaml")
            if (!file.isFile) continue
            val old = file.readText()
            // 旧的整表 xlit 换成逐组派生：长按选的第二个字母按原拼音认（见 mergedRules），点按的结果不变。
            var updated = EnglishCandidatePolicy.install(old.replace(CustomKeyboardLayout.legacyRule(layout), layout.mergedRules()))
            if (!updated.contains("cyime_neighbor_correction: true")) {
                val section = Regex("(?ms)^translator:\\r?\\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\\z)").find(updated) ?: continue
                val translator = section.value.replace(Regex("(?m)^  enable_correction:.*\\r?\\n"), "")
                    .replaceFirst(Regex("^translator:\\r?\\n"), "translator:\n  enable_correction: true\n  cyime_neighbor_correction: true\n")
                updated = updated.replaceRange(section.range, translator)
            }
            // 中文 26 键换成了商店里的版本时，布局的方案不跟着重新生成（refreshedSchema），旧文件里的纠错索引在这里拿掉。
            if (layout.mergedGroups.isNotEmpty() && Regex("(?m)^cyime_(?:omission|edit)_schema:").containsMatchIn(updated))
                updated = CustomKeyboardLayout.refineOnly(updated)
            if (updated == old) continue
            val backup = File(context.filesDir, "rime-upgrade-backups/neighbor-correction/${file.name}")
            if (!backup.exists()) { backup.parentFile!!.mkdirs(); writeAtomically(backup, old) }
            writeAtomically(file, updated)
        }
    }
    fun delete(context: Context, id: String) {
        val remaining = SchemaManager.getEnabledSchemas(context).filterNot { it == id }
        synchronized(this) {
            val old = load(context)
            require(old.any { it.id == id })
            val schema = File(SchemaManager.getRimeDir(context), "$id.schema.yaml")
            val previous = schema.takeIf { it.isFile }?.readText()
            // Remove only the schema we own; user dictionaries and learned data are retained.
            check(!schema.exists() || schema.delete()) { "无法删除布局配置" }
            File(schema.parentFile, "${CustomKeyboardLayout.ENGLISH_PREFIX}$id.schema.yaml").delete()
            try { persist(context, old.filterNot { it.id == id }) }
            catch (e: Exception) { if (previous != null) writeAtomically(schema, previous); throw e }
            cached = old.filterNot { it.id == id }
        }
        CustomLayoutSymbols.clear(context, id)
        LetterLayouts.clearIfUsing(context, id)
        // 删掉双拼在这个布局上的版本；正在用时换回那个双拼方案的 26 键。
        DoublePinyinSchemes.syncLayouts(context)
        if (SettingsPreferences.getCurrentSchema(context) == id) {
            SettingsPreferences.setCurrentSchema(context, "rime_ice")
            InputModes.selectProfile(context, "rime_ice")
        }
        SchemaManager.setEnabledSchemas(context, (remaining + "rime_ice").distinct())
        notifyChanged(context)
    }

    /** 快速重命名自建布局（不改变按键排列），同步重写其 .schema.yaml 并通知部署。 */
    fun rename(context: Context, id: String, newName: String) {
        val trimmed = newName.trim()
        require(trimmed.length in 1..32) { "布局名称需为 1 至 32 个字" }
        val existing = load(context).firstOrNull { it.id == id } ?: error("未找到该自定义布局")
        if (existing.name == trimmed) return
        save(context, existing.copy(name = trimmed))
    }
    /** 布局管理里的「滑动精确选字母」：存开关、重写导入方案的布局版本，再按改布局一样通知部署。在后台线程调用。 */
    fun setImportedExactSwipe(context: Context, on: Boolean) {
        SettingsPreferences.getPrefsPublic(context).edit().putBoolean(DoublePinyinSchemes.IMPORTED_EXACT_SWIPE, on).commit()
        DoublePinyinSchemes.syncLayouts(context)
        notifyChanged(context)
    }

    private fun notifyChanged(context: Context) {
        SettingsPreferences.getPrefsPublic(context).edit().putString(STATUS, "等待应用布局")
            .putLong(REVISION, System.currentTimeMillis()).apply()
    }
}
