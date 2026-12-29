package com.kingzcheung.xime.rime

/**
 * 统一辅助码（声调 / 笔画 / 形码，用户 11-30、12-01）：打拼音时任何一个字后面按「辅」（实体键盘 `），
 * 补这个字的形码、开头几笔或声调，整句照样出，只把这个字筛成对得上的。
 *
 * 这里只记“第几个输入位置后面补了什么”，不碰拼音：拼音照常进 Rime，辅助码不进编码。
 * 各位置算出“哪些字对得上”（[AuxCodeTables]）后交给引擎（RimeEngine.setAuxCode），引擎在造句、词、单字里只查集合。
 *
 * 每条条件的码记成一串：小写字母 = 形码，H S P N Z = 横竖撇点折，1–5 = 声调（5 轻声）。
 * 退格先退辅助码；删到条件前面（或换了一段输入）条件就没了，和引擎同一条规则（[prune]）。
 *
 * 引导后有两种筛法（12-22 他要把 1.15.109 的筛法加回来做成可选）：
 * - 筛最后一个字（默认）：补码记在刚打完的那个位置，收起后接着打拼音。
 * - 筛第一个字（[toggle] 的 fromFirst）：整串拼音打完再筛，补码只管还没选的第一个字，记在 [leading]，和位置无关；
 *   选掉一段后清空补码、接着筛剩下的第一个字（[chosen]），引导一直开着，直到上屏或自己收起。
 */
internal class AuxCodeSession {
    data class Condition(val offset: Int, val codes: String)

    private val conditions = ArrayList<Condition>()
    /** 输入在条件写下时的样子：条件前面的输入改了，这条就不算了。 */
    private var snapshot = ""
    /** 正在补码的那一条（按了「辅」还没完）。 */
    var openOffset: Int? = null
        private set
    /** 引导输入输满自动收起的那一条（如 he;dn）：紧接着按退格先删第二码并重开补码，再退第一码，再退引导步。 */
    private var autoClosedOffset: Int? = null
    /** 筛第一个字的码；null = 没在这样筛。输入一变就不算了（引擎的“^”那行同一条规则）。 */
    private var leading: String? = null
    private var leadingOpen = false

    val isEmpty: Boolean get() = conditions.isEmpty() && openOffset == null && leading == null
    val isOpen: Boolean get() = openOffset != null || leadingOpen
    /** 有没有在筛第一个字（引导开着，或码还留着）。 */
    val isLeading: Boolean get() = leading != null
    /** 正在从第一个字开始一个个筛（引导开着）。 */
    val isLeadingOpen: Boolean get() = leadingOpen

    fun conditions(): List<Condition> = conditions.toList()

    /** 只有键上划下 / 笔画行点下的笔画（横竖撇点折），没开着补码：辅助码开关都关着时也要留到上屏。 */
    fun strokesOnly(): Boolean {
        val lead = leading
        return !isOpen &&
            (lead == null || lead.all { it in "HSPNZ" }) &&
            conditions.all { c -> c.codes.all { it in "HSPNZ" } }
    }

    fun reset() {
        conditions.clear(); snapshot = ""; openOffset = null; autoClosedOffset = null
        leading = null; leadingOpen = false
    }

    /** 输入变了：去掉够不着或前面改过的条件。返回有没有变化。 */
    fun prune(input: String): Boolean {
        if (isEmpty) return false
        if (input.isEmpty()) { reset(); return true }
        val holds = { offset: Int -> offset in 1..input.length && offset <= snapshot.length &&
            input.regionMatches(0, snapshot, 0, offset) }
        val before = conditions.size
        conditions.removeAll { !holds(it.offset) }
        var changed = conditions.size != before
        if (openOffset?.let(holds) == false) { openOffset = null; changed = true }
        if (autoClosedOffset?.let { it != input.length || !holds(it) } == true) autoClosedOffset = null
        if (leading != null && input != snapshot) {
            // 同一段拼音删了、补了几个字母：码作废，引导还开着；换成别的输入就整个收起。
            leadingOpen = leadingOpen && (snapshot.startsWith(input) || input.startsWith(snapshot))
            leading = if (leadingOpen) "" else null
            changed = true
        }
        if (!isEmpty) snapshot = input
        return changed
    }

    /** 「辅」：在 [input] 结尾这个位置开一条（[fromFirst]：改成筛第一个字）；已经开着就收起。输入为空时什么都不做。 */
    fun toggle(input: String, fromFirst: Boolean = false): Boolean {
        if (isOpen) { close(); return true }
        if (input.isEmpty()) return false
        prune(input)
        snapshot = input
        if (fromFirst) {
            leading = leading ?: ""
            leadingOpen = true
            autoClosedOffset = null
            return true
        }
        openOffset = input.length
        autoClosedOffset = null
        return true
    }

    /** 从候选里选掉了前面一段、还剩 [input] 没选完：第一个字换了，码清空，引导开着就接着筛。返回有没有变化。 */
    fun chosen(input: String): Boolean {
        if (leading == null) return false
        if (input.isEmpty()) { reset(); return true }
        val open = leadingOpen
        prune(input)
        snapshot = input
        leadingOpen = open
        leading = if (open) "" else null
        return true
    }

    fun close() {
        if (leadingOpen) {
            leadingOpen = false
            if (leading.isNullOrEmpty()) leading = null
            return
        }
        autoClosedOffset = null
        val offset = openOffset ?: return
        openOffset = null
        conditions.removeAll { it.offset == offset && it.codes.isEmpty() }
    }

    /** 引导输入输满形码或单声调后自动收起：紧接着退格可重新回到补码态并把引导键也算作一步退格。 */
    fun autoClose() {
        val offset = openOffset ?: return
        openOffset = null
        if (codesAt(offset).isEmpty()) {
            conditions.removeAll { it.offset == offset }
            autoClosedOffset = null
        } else {
            autoClosedOffset = offset
        }
    }

    /** 给开着的那条加一个码。声调只留最后一个，形码最多 [shapeLength] 个。 */
    fun add(code: Char, shapeLength: Int = 2): Boolean {
        if (leadingOpen) {
            leading = with(leading.orEmpty(), code, shapeLength) ?: return false
            return true
        }
        val offset = openOffset ?: return false
        put(offset, with(codesAt(offset), code, shapeLength) ?: return false)
        return true
    }

    private fun with(current: String, code: Char, shapeLength: Int): String? = when {
        code in '1'..'5' -> current.filterNot { it in '1'..'5' } + code
        isShape(code) -> if (current.count(::isShape) >= shapeLength) null else current + code
        code in "HSPNZ" -> current + code
        else -> null
    }

    /** 刚收起的那条（就在输入结尾、后面没打别的）补声调：「辅 ky」自动收起后再按 4。 */
    fun addToneAtEnd(input: String, tone: Char): Boolean {
        if (tone !in '1'..'5' || input.isEmpty()) return false
        prune(input)
        val offset = input.length
        val current = conditions.firstOrNull { it.offset == offset }?.codes ?: ""
        snapshot = input
        put(offset, current.filterNot { it in '1'..'5' } + tone)
        return true
    }

    /** 大写字母直接给当前音节末尾追加 1–2 个形码（xiaoLD / xnLD），不保持补码打开态，后续小写字母照常作为下一字音码。 */
    fun addShapeAtEnd(input: String, shape: Char, shapeLength: Int = 2): Boolean {
        if (!isShape(shape) || input.isEmpty()) return false
        prune(input)
        if (leadingOpen) return add(shape, shapeLength)
        if (openOffset != null) close()
        autoClosedOffset = null
        val offset = input.length
        val current = codesAt(offset)
        if (current.count(::isShape) >= shapeLength) return false
        snapshot = input
        put(offset, current + shape)
        return true
    }

    /**
     * 键盘上划笔画、展开页笔画行统一入口：
     * - [fromFirst] = true（逐字筛选）：挂在 [leading] 筛第一个未确定字，选定后自动清空，不强制锁定补码态；
     * - [fromFirst] = false（末字筛选）：沿用 [addStrokeAtEnd] 筛当前输入结尾那个字。
     */
    fun addStroke(input: String, stroke: Char, fromFirst: Boolean): Boolean {
        if (stroke !in "HSPNZ" || input.isEmpty()) return false
        prune(input)
        if (leadingOpen) return add(stroke)
        if (fromFirst) {
            if (openOffset != null) close()
            autoClosedOffset = null
            snapshot = input
            leading = (leading ?: "") + stroke
            return true
        }
        return addStrokeAtEnd(input, stroke)
    }

    /**
     * 键盘上划笔画、展开页笔画行（12-13 他：两套笔画筛选要统一）：给当前输入结尾那个字加一笔，不打开补码态，
     * 后面的字母照常是拼音；和「辅」小键盘的笔画是同一条条件，整句候选都按它筛，退格一笔一笔退。
     */
    fun addStrokeAtEnd(input: String, stroke: Char): Boolean {
        if (stroke !in "HSPNZ" || input.isEmpty()) return false
        prune(input)
        if (leadingOpen) return add(stroke)
        if (openOffset == input.length) return add(stroke)
        if (openOffset != null) close()
        autoClosedOffset = null
        val offset = input.length
        snapshot = input
        put(offset, codesAt(offset) + stroke)
        return true
    }

    /** 开着的那条还没补任何码。 */
    fun openCodesEmpty(): Boolean = if (leadingOpen) leading.isNullOrEmpty() else openOffset?.let { codesAt(it).isEmpty() } ?: false

    fun shapeCount(): Int = if (leadingOpen) leading.orEmpty().count(::isShape) else openOffset?.let { o -> codesAt(o).count(::isShape) } ?: 0

    fun shapeCountAtEnd(input: String): Int =
        if (input.isEmpty()) 0 else codesAt(input.length).count(::isShape)

    /** 退格：开着的那条先退一个码，退空就收起；没开着时只退正好在输入结尾的那条。没东西可退返回 false，退格照常删拼音。 */
    fun backspace(input: String): Boolean {
        prune(input)
        leading?.let { codes ->
            if (codes.isEmpty()) close()
            else {
                leading = codes.dropLast(1)
                if (!leadingOpen && codes.length == 1) leading = null
            }
            return true
        }
        val offset = openOffset ?: input.length.takeIf { end -> conditions.any { it.offset == end } } ?: return false
        val current = codesAt(offset)
        if (current.isEmpty()) {
            if (openOffset == offset) { close(); return true }
            return false
        }
        val next = current.dropLast(1)
        put(offset, next)
        if (autoClosedOffset == offset) {
            autoClosedOffset = null
            openOffset = offset
        } else if (openOffset != offset && next.isEmpty()) {
            conditions.removeAll { it.offset == offset }
        }
        return true
    }

    private fun codesAt(offset: Int): String = conditions.firstOrNull { it.offset == offset }?.codes ?: ""

    private fun put(offset: Int, codes: String) {
        val index = conditions.indexOfFirst { it.offset == offset }
        if (index >= 0) conditions[index] = Condition(offset, codes)
        else { conditions.add(Condition(offset, codes)); conditions.sortBy { it.offset } }
    }

    /**
     * 交给引擎的条件（每行“位置\t对得上的字”，筛第一个字的那行位置写“^”）。
     * 逐字筛选（leading）下若当前笔画/形码没有匹配任何字，写入私有区占位符 [NO_MATCH_SENTINEL] 触发明确空候选，
     * 保留当前输入供用户退格，绝不突然退回未筛选整句。
     */
    fun spec(allowed: (String) -> String?): String = buildString {
        leading?.takeIf { it.isNotEmpty() }?.let { codes ->
            val chars = allowed(codes) ?: NO_MATCH_SENTINEL
            append("^\t").append(chars)
        }
        for (c in conditions) {
            if (c.codes.isEmpty()) continue
            val chars = allowed(c.codes) ?: continue
            if (isNotEmpty()) append('\n')
            append(c.offset).append('\t').append(chars)
        }
    }

    /** 候选栏拼音后面显示的：辅 ky·丶ˋ，开着的那条后面加 _。 */
    fun label(): String {
        if (isEmpty) return ""
        val first = leading?.let { codes -> codes.map(::glyph).joinToString("") + if (leadingOpen) "_" else "" }
        val parts = conditions.filter { it.codes.isNotEmpty() || it.offset == openOffset }.map { c ->
            c.codes.map(::glyph).joinToString("") + if (c.offset == openOffset) "_" else ""
        }.toMutableList()
        if (openOffset != null && conditions.none { it.offset == openOffset }) parts += "_"
        if (first != null) parts.add(0, first)
        return if (parts.isEmpty()) "" else "辅 " + parts.joinToString("·")
    }

    companion object {
        /** 逐字筛选无匹配时送给引擎的私有区占位符（不会命中任何真实汉字或词），保留输入并提示无匹配。 */
        const val NO_MATCH_SENTINEL = "\uE000"
        // 只在会话中用全角标记合并键点按，不能与精确左滑、笔画大写码混淆。
        fun isShape(code: Char) = code in 'a'..'z' || code in 'ａ'..'ｚ'
        fun mergedShape(letter: Char) = 'ａ' + (letter - 'a')
        fun glyph(code: Char): String = when (code) {
            in 'ａ'..'ｚ' -> ('a' + (code - 'ａ')).toString()
            'H' -> "一"; 'S' -> "丨"; 'P' -> "丿"; 'N' -> "丶"; 'Z' -> "乛"
            '1' -> "ˉ"; '2' -> "ˊ"; '3' -> "ˇ"; '4' -> "ˋ"; '5' -> "·"
            else -> code.toString()
        }
    }
}
