package com.kingzcheung.xime.rime

/** Owns an uncommitted composition; editing never rewrites host text. */
data class PinyinEditSession(
    val inputSessionId: Long,
    val schemaId: String,
    val expectedInput: String,
    val protectedInput: String,
    val protectedText: String,
    val text: String,
    val caret: Int,
    val isT9: Boolean,
    val t9RemainingDigits: String = "",
    val t9SelectionCount: Long = 0,
    /**
     * 自动分割落在第几个键后面（引擎读音里的音节分界，手动分词号不算）。只在编辑条里画成空格，
     * 不在 [text] 里：退格删不到它，不占一次删除（用户 12-06：空格表示自动分割，分词号表示手动分割，后者占用删除）。
     */
    val automaticBreaks: List<Int> = emptyList(),
) {
    private val active = java.util.concurrent.atomic.AtomicBoolean(true)
    internal fun invalidate() { active.set(false) }
    internal fun isActive(): Boolean = active.get()
}

/** The host and engine can use different separators for the same syllable boundary. */
internal fun PinyinEditSession.inlineOffset(code: String): Int? {
    if (!code.startsWith(protectedText)) return null
    val suffix = hostCode(code.drop(protectedText.length).replace(' ', '\'').replace('\u00A0', '\''))
    if (suffix == text) return protectedText.length + caret
    if (sameKeySequence(suffix, text)) return protectedText.length + mapCodeOffset(text, suffix, caret)
    return doublePinyinCaretMap(suffix)?.let { protectedText.length + it.displayOffset(caret) }
}

internal fun PinyinEditSession.editOffset(code: String, offset: Int): Int? {
    if (!code.startsWith(protectedText)) return null
    val suffix = hostCode(code.drop(protectedText.length).replace(' ', '\'').replace('\u00A0', '\''))
    val local = (offset - protectedText.length).coerceIn(0, suffix.length)
    if (suffix == text) return local
    if (sameKeySequence(suffix, text)) return mapCodeOffset(suffix, text, local)
    return doublePinyinCaretMap(suffix)?.rawOffset(local)
}

/** 14 键、自建合并键与九键在删改后读音字母或大小写可能变化，但仍与底层按键逐位一一对应。 */
private fun PinyinEditSession.sameKeySequence(a: String, b: String): Boolean {
    val la = a.replace("'", "")
    val lb = b.replace("'", "")
    if (la == lb) return true
    if (la.length != lb.length) return false
    if (isT9) {
        return la.indices.all { i -> t9KeyOf(la[i].lowercaseChar()) == t9KeyOf(lb[i].lowercaseChar()) }
    }
    val profile = com.kingzcheung.xime.settings.InputProfiles.describe(schemaId)
    val groups = if (profile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14) merged14Groups else
        com.kingzcheung.xime.settings.CustomKeyboardLayouts.forSchema(schemaId)?.mergedGroups.orEmpty()
    if (groups.any { it.length > 1 }) {
        return la.indices.all { i ->
            groupRepresentative(la[i], groups) == groupRepresentative(lb[i], groups)
        }
    }
    return !PinyinEditBuffer.keepsCase(schemaId) && la.equals(lb, ignoreCase = true)
}

/** 笔画编码在输入框里可能显示成笔画（设置开着），一个笔画对一个字母，换回字母再对位置。 */
private fun PinyinEditSession.hostCode(suffix: String): String =
    if (!isT9 && PinyinEditBuffer.isStrokeCode(schemaId)) strokeLetters(suffix) else suffix

/**
 * 26 键双拼的输入框显示全拼、编辑缓冲是双拼键：按方案键位对位置。不对的话，点了前面的拼音，
 * 编辑光标还留在末尾，删除删的是最后的键（11-08 小鹤双拼反馈）。
 */
private fun PinyinEditSession.doublePinyinCaretMap(suffix: String): DoublePinyinCaretMap? {
    if (isT9 || com.kingzcheung.xime.settings.InputProfiles.describe(schemaId).scheme !=
        com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN) return null
    val own = com.kingzcheung.xime.settings.DoublePinyinSchemes.find(schemaId)
    val schemes = if (own != null) listOf(own) else com.kingzcheung.xime.settings.DoublePinyinScheme.BUILTINS
    return schemes.firstNotNullOfOrNull { DoublePinyinCaretMap.build(suffix, text, it) }
}

/** Preserve which side of a visible boundary the user selected when both texts have one. */
internal fun mapCodeOffset(from: String, to: String, offset: Int): Int {
    val position = offset.coerceIn(0, from.length)
    val keys = codeKeysBefore(from, position)
    val fromBoundary = offsetAfterCodeKeys(from, keys)
    val toBoundary = offsetAfterCodeKeys(to, keys)
    val afterSeparator = (position - fromBoundary).coerceAtLeast(0)
    val separatorCount = to.drop(toBoundary).takeWhile { it == '\'' }.length
    return toBoundary + afterSeparator.coerceAtMost(separatorCount)
}

internal object PinyinEditBuffer {
    fun supports(schema: String): Boolean =
        com.kingzcheung.xime.settings.InputProfiles.describe(schema).capabilities.editableCode

    fun normalizedT9(text: String): String = text.lowercase().replace('ü', 'v')
        .replace(' ', '\'').filter { it in 'a'..'z' || it in '2'..'9' || it == '\'' }

    fun normalized(text: String): String = text.lowercase().replace('ü', 'v')
        .replace(' ', '\'').filter { it in 'a'..'z' || it == '\'' }

    /** 编码分大小写的方案（英文单词，打 Hello 出 Hello）留着大写字母，别的同 [normalized]。 */
    fun normalized(text: String, keepCase: Boolean): String = if (!keepCase) normalized(text)
        else text.replace(' ', '\'').filter { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' }

    /** 双拼的分号是韵母键（微软双拼 ; = ing），编辑时和字母一样留着（#365：p;vg 改不了前面的 p）。 */
    fun normalized(text: String, keepCase: Boolean, keepSemicolon: Boolean): String =
        if (!keepSemicolon) normalized(text, keepCase)
        else text.split(';').joinToString(";") { normalized(it, keepCase) }

    /**
     * 笔画编码：通配符 * 是编码（一笔），编辑时和字母一样留着；分词号连打、打在开头都算数
     * （n 个分词号 = n+1 个字，空段代表任意一个字，11-18），不合并、不去掉。
     */
    fun isStrokeCode(schema: String): Boolean =
        com.kingzcheung.xime.settings.InputProfiles.describe(schema).capabilities.editableStrokeCode

    /** [normalized]，笔画编码另外留着通配符 *。 */
    fun normalized(text: String, keepCase: Boolean, keepSemicolon: Boolean, keepWildcard: Boolean): String =
        if (!keepWildcard) normalized(text, keepCase, keepSemicolon)
        else text.split('*').joinToString("*") { normalized(it, keepCase, keepSemicolon) }

    fun keepsSemicolon(schema: String): Boolean =
        com.kingzcheung.xime.settings.InputProfiles.describe(schema).scheme ==
            com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN

    fun keepsCase(schema: String): Boolean =
        com.kingzcheung.xime.settings.InputProfiles.describe(schema).capabilities.caseSensitiveCode

    /** 去掉开头的分隔符（光标跟着往前挪）；编码开头的分隔符不分开任何音节。 */
    fun dropLeadingSeparators(text: String, caret: Int): Pair<String, Int> {
        val lead = text.takeWhile { it == '\'' }.length
        return if (lead == 0) text to caret else text.drop(lead) to (caret - lead).coerceAtLeast(0)
    }

    fun mergeSeparators(text: String, caret: Int): Pair<String, Int> {
        val result = StringBuilder()
        var newCaret = 0
        text.forEachIndexed { index, char ->
            if (char != '\'' || result.isEmpty() || result.last() != '\'') result.append(char)
            if (index < caret) newCaret = result.length
        }
        return result.toString() to newCaret
    }
}

/** Maps engine syllables to code. Editor sessions retain these boundaries as editable text. */
internal class PinyinEditDisplay(raw: String, preedit: String, isT9: Boolean = false,
    includeAutomaticBoundaries: Boolean = true, isMerged14: Boolean = false, groups: List<String> = if (isMerged14) merged14Groups else emptyList()) {
    val text: String
    private val offsets: List<Int>
    init {
        val visible = PinyinEditBuffer.normalized(preedit)
        val boundaries = mutableSetOf<Int>()
        val reading = visible.replace("'", "")
        val input = raw.replace("'", "")
        fun digit(c: Char): Char = when (c) {
            in 'a'..'c' -> '2'; in 'd'..'f' -> '3'; in 'g'..'i' -> '4'
            in 'j'..'l' -> '5'; in 'm'..'o' -> '6'; in 'p'..'s' -> '7'
            in 't'..'v' -> '8'; in 'w'..'z' -> '9'; else -> c
        }
        // Numeric keys remain ambiguous in the engine, but display its actual reading.
        // Literal letters and caret offsets retain their original identity.
        val matches = input.length == reading.length && input.indices.all {
            input[it] == reading[it] || isT9 && input[it] in '2'..'9' && input[it] == digit(reading[it]) ||
                groups.isNotEmpty() && groupRepresentative(input[it], groups) == groupRepresentative(reading[it], groups)
        }
        if (matches) {
            var letters = 0
            visible.forEach { if (it == '\'') boundaries.add(letters) else letters++ }
        }
        val mapping = mutableListOf(0)
        text = buildString {
            var letters = 0
            raw.forEachIndexed { index, character ->
                if (includeAutomaticBoundaries && character != '\'' && letters in boundaries && isNotEmpty() && last() != '\'') {
                    append('\''); mapping.add(index)
                }
                append(if (matches && (character in '2'..'9' || groups.isNotEmpty() && character != '\'')) reading[letters] else character); mapping.add(index + 1)
                if (character != '\'') letters++
            }
        }
        offsets = mapping
    }
    fun rawOffset(display: Int): Int = offsets[display.coerceIn(0, offsets.lastIndex)]
    fun displayOffset(raw: Int): Int = offsets.indexOfLast { it <= raw }.coerceAtLeast(0)
}

/**
 * 14 键的编辑缓冲显示读音（hao），引擎里是按过的键（GAO，大写是合并键）。在编码中间删字母或插键时，
 * 没动的字母照旧送当初按的键，只有新插的是新的。不能把显示的字母当精确字母送进引擎：没认出读音的地方
 * 显示的是键上第一个字母，完完全全的 wwqq 会变成精确的 qqqq，hao 变成 gao（11-13 反馈：14 键挪光标后删除、新增就乱了）。
 * 返回与 [text] 逐字对齐的按键（分隔符照抄）；字母数和按键数对不上时 null，调用方照旧送 [text]。
 */
internal fun merged14KeysOf(text: String, engineCode: String): String? {
    val keys = engineCode.filter { it != '\'' && !it.isWhitespace() }
    if (keys.length != text.count { it != '\'' }) return null
    var next = 0
    return text.map { if (it == '\'') '\'' else keys[next++] }.joinToString("")
}

/** 14 键的合并键（qw）在编辑缓冲里显示键上第一个字母，送进引擎是大写的合并键（Q）；单字母键（l、m）原样。 */
internal fun merged14TapDisplay(group: String): String = group.take(1)
internal fun merged14TapKey(group: String): String = if (group.length > 1) group.take(1).uppercase() else group

/** Nine-key code and its displayed reading match key for key; syllable delimiters are not keys. */
internal fun codeKeysBefore(text: String, caret: Int): Int = text.take(caret.coerceAtLeast(0)).count { it != '\'' }

/** Offset just after the first [keys] keys of [text]; 0 for none, the end when it has fewer. */
internal fun offsetAfterCodeKeys(text: String, keys: Int): Int {
    if (keys <= 0) return 0
    var seen = 0
    text.forEachIndexed { index, c -> if (c != '\'' && ++seen == keys) return index + 1 }
    return text.length
}

/**
 * 屏上拼音（气泡、小签、整行）里的一个「字母」：拼音字母、带声调的字母、九键数字、双拼的分号。
 * 空格、隔音符、零宽空格、光标竖线、已经选好的汉字都不算。点拼音打开编辑时按「点在第几个字母后面」对位置。
 */
internal fun isPreeditLetter(c: Char): Boolean = c == ';' ||
    (c.isLetterOrDigit() && Character.UnicodeScript.of(c.code) != Character.UnicodeScript.HAN)

/** [text] 里 [offset] 前面有几个 [isPreeditLetter]。 */
internal fun preeditLettersBefore(text: String, offset: Int): Int =
    text.take(offset.coerceIn(0, text.length)).count(::isPreeditLetter)

/** [text] 里第 [letters] 个 [isPreeditLetter] 之后的位置；0 个时是第一个字母前面（跳过前面选好的汉字），不够时是末尾。 */
internal fun offsetAfterPreeditLetters(text: String, letters: Int): Int {
    if (letters <= 0) return text.indexOfFirst(::isPreeditLetter).takeIf { it >= 0 } ?: text.length
    var seen = 0
    text.forEachIndexed { index, c -> if (isPreeditLetter(c) && ++seen == letters) return index + 1 }
    return text.length
}

/** 自动音节空格仅用于显示，手动分词在编辑缓冲里和按键一样占一位。 */
internal fun editT9Keys(text: String, caret: Int, key: String): Pair<String, Int> {
    val keys = text.filterNot { it == ' ' }.map(::t9KeyOf).joinToString("")
    val before = text.take(caret).count { it != ' ' }
    return if (key == "delete") {
        if (before == 0) keys to 0 else keys.removeRange(before - 1, before) to before - 1
    } else (keys.take(before) + key + keys.drop(before)) to before + 1
}

/** The reading after its first [keys] keys, keeping its own syllable boundaries. */
internal fun dropReadingKeys(reading: String, keys: Int): String {
    val start = offsetAfterCodeKeys(reading.replace(' ', '\''), keys)
    return reading.drop(start).trimStart(' ', '\'')
}

/** Preserve confirmed Chinese text and real codes; make Latin syllable spaces visible. */
internal fun pinyinPreviewText(preedit: String): String = preedit.trim()
    .replace(Regex("(?<=[a-zA-ZüÜ;0-9]\\|?)\\s+(?=[a-zA-ZüÜ;0-9])"), "'")

/**
 * 字母键盘（26 键、14 键、双拼）的编码显示：自动分割画空格，手动分词号画 '（用户 12-06：空格表示自动分割，分词号表示手动分割；
 * 九键早就这样，见 [t9MarkedPreedit]）。按原始输入 [input] 里手动 ' 的位置分：编码末尾那段的字母和输入最后几个键逐个对得上时，
 * 分隔符后面剩下的键数正是输入里某个 ' 后面的键数，就是手动的，否则是自动的。对不上（双拼显示全拼、纠错读音等）时返回 null。
 */
internal fun markPreeditSeparators(preedit: String, input: String, sameKey: (Char, Char) -> Boolean): String? {
    fun separator(c: Char) = c == ' ' || c == '\''
    fun key(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == 'ü' || c == 'Ü' || c == ';' || c in '0'..'9'
    var start = preedit.length
    while (start > 0 && (key(preedit[start - 1]) || separator(preedit[start - 1]))) start--
    val lead = preedit.substring(start).takeWhile(::separator)
    val tail = preedit.substring(start + lead.length)
    val letters = tail.filter(::key)
    val keys = input.filter { it != '\'' && !it.isWhitespace() }
    if (letters.isEmpty() || letters.length > keys.length || !tail.all { key(it) || separator(it) }) return null
    val last = keys.takeLast(letters.length)
    if (letters.indices.any { !sameKey(letters[it], last[it]) }) return null
    val manual = HashSet<Int>()
    var after = 0
    for (i in input.indices.reversed()) if (input[i] == '\'') manual += after else if (!input[i].isWhitespace()) after++
    val out = StringBuilder(preedit.length).append(preedit, 0, start).append(lead)
    var remaining = letters.length
    var i = 0
    while (i < tail.length) {
        val c = tail[i]
        if (!separator(c)) { out.append(c); remaining--; i++; continue }
        var end = i
        while (end < tail.length && separator(tail[end])) end++
        // 末尾按下的分词号（还没打下一个字）照原样。
        if (end == tail.length) { out.append(tail, i, end); break }
        out.append(if (remaining in manual) '\'' else ' ')
        i = end
    }
    return out.toString()
}

internal fun editablePreeditText(
    text: String,
    schema: String,
    isAscii: Boolean,
    input: String? = null,
    apostropheSeparator: Boolean = false,
): String {
    if (isAscii) return text
    val profile = com.kingzcheung.xime.settings.InputProfiles.describe(schema)
    if (!profile.capabilities.editablePinyin) return text
    // 开启「拼音用分词号分隔」时，拼音系（含全拼、双拼、14 键、自建合键、九键、万象）的自动分割也显示 '；英文单词方案不受影响。
    if (apostropheSeparator && profile.scheme != com.kingzcheung.xime.settings.InputScheme.WORDS) {
        return pinyinPreviewText(text)
    }
    if (profile.layout.kind == com.kingzcheung.xime.settings.LayoutKind.T9) return text
    if (input.isNullOrEmpty() || PinyinEditBuffer.isStrokeCode(schema)) return pinyinPreviewText(text)
    val groups = com.kingzcheung.xime.settings.CustomKeyboardLayouts.forSchema(schema)?.rows?.flatten()
        ?: if (profile.layout == com.kingzcheung.xime.settings.InputLayout.MERGED14) merged14Groups else emptyList()
    fun plain(c: Char) = if (c == 'ü' || c == 'Ü') 'v' else c.lowercaseChar()
    return markPreeditSeparators(text.trim(), input) { a, b ->
        if (groups.isNotEmpty()) groupRepresentative(plain(a), groups) == groupRepresentative(plain(b), groups) else plain(a) == plain(b)
    } ?: pinyinPreviewText(text)
}

internal val merged14Groups = listOf("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "l", "zx", "cv", "bn", "m")

/** Only substitute a dictionary reading when every entered key is accounted for. */
internal fun groupRepresentative(c: Char, groups: List<String>): Char = groups.firstOrNull { c.lowercaseChar() in it }?.first() ?: c
internal fun merged14Preedit(raw: String, preedit: String, spelling: String, groups: List<String> = merged14Groups): String {
    val full = spelling.trim()
    if (full.isEmpty() || full.any { it !in 'a'..'z' && it != '\'' && !it.isWhitespace() && it != 'ü' }) return preedit
    val input = PinyinEditBuffer.normalized(raw).replace("'", "")
    fun fits(reading: String): Boolean {
        val letters = PinyinEditBuffer.normalized(reading).replace("'", "")
        return input.isNotEmpty() && input.length == letters.length && input.indices.all {
            groupRepresentative(input[it], groups) == groupRepresentative(letters[it], groups) }
    }
    val reading = full.takeIf(::fits) ?: shortenedReading(preedit, full, groups)?.takeIf(::fits) ?: return preedit
    return PinyinEditDisplay(raw, reading, groups = groups).text
}

/**
 * 最后（或中间）的音节只按了开头几个键时（GUABGG 的首选广告，gao 只按了 g），读音按 Rime 编码里每段的键数截短：
 * guang g。读音比键多就对不上，编码条以前退回键上第一个字母 guabg'g（11-29 平板 14 键）。
 * 段数和音节数不同、或某段的键不是那个音节的开头时 null。一个键只算一个字母，zh 打了 z 就显示 z。
 */
internal fun shortenedReading(preedit: String, reading: String, groups: List<String>): String? {
    val segments = PinyinEditBuffer.normalized(preedit).split('\'').filter { it.isNotEmpty() }
    val syllables = PinyinEditBuffer.normalized(reading).split('\'').filter { it.isNotEmpty() }
    if (segments.isEmpty() || segments.size != syllables.size) return null
    val shortened = segments.zip(syllables).map { (keys, syllable) ->
        if (keys.length > syllable.length || keys.indices.any {
                groupRepresentative(keys[it], groups) != groupRepresentative(syllable[it], groups) }) return null
        syllable.take(keys.length)
    }
    return shortened.joinToString(" ").takeIf { it != syllables.joinToString(" ") }
}

/**
 * 「双拼编码显示全拼」开着时合并键（14 键、自建布局）上的双拼：打的键和首选读音换成的双拼键 [keysReading] 逐个对得上，
 * 就显示首选的全拼 [spelling]（shuang'pin），和 26 键双拼一样；首选只盖住前面几个键时，后面没对上的键照打的显示。
 * 最后一个字只按了一个键（广告 gl gc 只按了 glg）时，这个字显示声母（guang'g；zh ch sh 整个显示），和双拼九键一样；
 * 以前读音比按键长就对不上，编码条显示双拼键 gl'g（11-29 平板 14 键小鹤）。
 * 一个键都对不上时返回 null，照原来显示双拼键。
 */
internal fun mergedDoublePinyinFullPreedit(raw: String, keysReading: String, spelling: String, groups: List<String>): String? {
    val input = PinyinEditBuffer.normalized(raw).replace("'", "")
    val keySyllables = PinyinEditBuffer.normalized(keysReading).split('\'').filter { it.isNotEmpty() }
    val syllables = spelling.trim().split(' ', '\'').filter { it.isNotEmpty() }
    if (keySyllables.isEmpty() || syllables.isEmpty() || input.isEmpty()) return null
    if (syllables.any { syllable -> syllable.any { it !in 'a'..'z' && it != 'ü' } }) return null
    fun same(a: Char, b: Char) = groupRepresentative(a, groups) == groupRepresentative(b, groups)
    // 双拼键和全拼音节一一对应时逐字对；对不上（读音里有方案拼不出的音节）时按整串对，不截短。
    if (keySyllables.size != syllables.size) {
        val keys = keySyllables.joinToString("")
        if (keys.length > input.length || keys.indices.any { !same(input[it], keys[it]) }) return null
        val rest = input.drop(keys.length)
        return syllables.joinToString("'") + if (rest.isEmpty()) "" else "'$rest"
    }
    val shown = mutableListOf<String>()
    var used = 0
    for ((index, keys) in keySyllables.withIndex()) {
        val left = input.length - used
        if (left >= keys.length) {
            if (keys.indices.any { !same(input[used + it], keys[it]) }) return null
            shown.add(syllables[index])
            used += keys.length
            continue
        }
        // 只有最后一个字可以只按一部分；还有字一个键都没按时对不上。
        if (left <= 0 || index != keySyllables.lastIndex || (0 until left).any { !same(input[used + it], keys[it]) }) return null
        val pinyin = syllables[index]
        val retroflex = pinyin.length > 2 && pinyin[1] == 'h' && pinyin[0] in "zcs"
        shown.add(pinyin.take(if (retroflex) 2 else 1))
        used += left
    }
    val rest = input.drop(used)
    return shown.joinToString("'") + if (rest.isEmpty()) "" else "'$rest"
}

/** 14 键编码条找读音时，除了首选再往后看几个候选。 */
internal const val MERGED14_READING_LOOKAHEAD = 8

/**
 * 依次用 [readings] 里的读音换合并键编码，用第一个把每个键都对上的；都对不上照旧返回 [preedit]（Rime 的原码）。
 * 首选是英文词、混合词或没有读音的短语时，它的注释对不上，后面候选的读音常能对上，不用再显示大写原码。
 */
internal fun merged14PreeditFrom(raw: String, preedit: String, readings: List<String>, groups: List<String> = merged14Groups): String {
    for (reading in readings) {
        if (reading.isBlank()) continue
        val shown = merged14Preedit(raw, preedit, reading, groups)
        if (shown != preedit) return shown
    }
    return preedit
}

/** Multi-tap exists only in the explicit pinyin editor, never in ordinary composition. */
internal class PinyinMultiTap {
    private var group = ""
    private var previousText = ""
    private var previousCaret = -1
    private var previousTime = Long.MIN_VALUE
    private var index = 0
    fun reset() { group = ""; previousCaret = -1 }
    fun press(text: String, caret: Int, letters: String, timeMs: Long): Pair<String, Int> {
        val cycling = group == letters && text == previousText && caret == previousCaret &&
            caret > 0 && timeMs - previousTime in 0..650
        index = if (cycling) (index + 1) % letters.length else 0
        val position = if (cycling) caret - 1 else caret
        val next = text.take(position) + letters[index] + text.drop(caret)
        group = letters; previousText = next; previousCaret = position + 1; previousTime = timeMs
        return next to previousCaret
    }
}

/**
 * 编辑条里的自动分割（用户 12-06：空格表示自动分割，分词号表示手动分割；手动的占一次删除，自动的不占）。
 * [text] 是编辑缓冲（按键和手动分词号），[reading] 是引擎的读音（分割是空格或 '）。读音里的分割落在第几个键后面、
 * 缓冲里那里又没有手动分词号的，就是自动分割。读音和按键逐个对不上时返回空：编辑条不画，不猜。
 */
internal fun automaticEditBreaks(text: String, reading: String, sameKey: (Char, Char) -> Boolean): List<Int> {
    fun separator(c: Char) = c == '\'' || c.isWhitespace()
    val keys = text.filterNot(::separator)
    val letters = reading.filterNot(::separator)
    if (keys.isEmpty() || keys.length != letters.length || keys.indices.any { !sameKey(keys[it], letters[it]) }) return emptyList()
    val manual = HashSet<Int>()
    var count = 0
    for (c in text) if (c == '\'') manual += count else if (!separator(c)) count++
    val breaks = ArrayList<Int>()
    count = 0
    for (c in reading) {
        if (!separator(c)) { count++; continue }
        if (count in 1 until keys.length && count !in manual && breaks.lastOrNull() != count) breaks += count
    }
    return breaks
}

/**
 * 字母键盘在编码中间改了键之后，Rime 只转换光标前的编码，光标后的键原样接在末尾（zhe dui|ma 读成 zhe duima），
 * 引擎读音里没有光标后的分界。光标前用引擎新读音的分界 [fresh]，光标后沿用改之前的分界 [old]（按增删的键数挪）。
 * [oldText]/[oldCaret] 是改之前的编辑缓冲和光标，[text]/[caret] 是改之后的。
 */
internal fun mergeEditBreaks(fresh: List<Int>, old: List<Int>, oldText: String, oldCaret: Int, text: String, caret: Int): List<Int> {
    val before = codeKeysBefore(text, caret)
    val oldBefore = codeKeysBefore(oldText, oldCaret)
    val total = codeKeysBefore(text, text.length)
    val delta = total - codeKeysBefore(oldText, oldText.length)
    val manual = HashSet<Int>()
    var count = 0
    for (c in text) if (c == '\'') manual += count else count++
    return (fresh.filter { it <= before } + old.filter { it >= oldBefore }.map { it + delta }.filter { it >= before })
        .filter { it in 1 until total && it !in manual }.distinct().sorted()
}

/**
 * 字母键盘编辑条更新自动分割：
 * - 引擎已给出整串读音（[fullBreaks] 非 null：改码时 `nativeSetInput` 完成后、或只挪光标回到末尾时）直接采用整串分界，
 *   避免把改前残段的分界带到改后（如 `hobgmeng` 改 `b→n` 成 `hongmeng` 时残留 `hon g meng`）。
 * - 仅在编码中间移动光标（[changed] 为 false 且无整串读音）时保留 [oldBreaks]。
 * - 兜底路径（改码但未拿到整串读音）沿用 [mergeEditBreaks]。
 */
internal fun resolveLetterEditBreaks(
    changed: Boolean,
    fullBreaks: List<Int>?,
    oldBreaks: List<Int>,
    oldText: String,
    oldCaret: Int,
    text: String,
    caret: Int,
    fallbackFreshBreaks: () -> List<Int>,
): List<Int> = when {
    fullBreaks != null -> fullBreaks
    !changed -> oldBreaks
    caret >= text.length -> fallbackFreshBreaks()
    else -> mergeEditBreaks(fallbackFreshBreaks(), oldBreaks, oldText, oldCaret, text, caret)
}

/**
 * 九键双拼的编辑条显示双拼键（[t9DoublePinyinKeys] 给的 [codes] 每个音节之间都有 '），读音 [reading] 里的分割和它一一对应：
 * 空格是自动分割，' 是手动分割（只有手动的进编辑缓冲，见 ImePreeditEditor.t9EditReading）。返回自动分割在第几个键后面。
 */
internal fun t9DoublePinyinEditBreaks(codes: String, reading: String): List<Int> {
    val separators = reading.filter { it == ' ' || it == '\'' }
    val breaks = ArrayList<Int>()
    var keys = 0
    var index = 0
    for (c in codes) {
        if (c != '\'') { keys++; continue }
        if (separators.getOrNull(index++) != '\'') breaks += keys
    }
    return breaks
}

/**
 * 合并键（14 键/自定义合键）计算显示编码前，核对引擎返回的 [preedit] 是否真的以已确认汉字 [prefix] 开头。
 * 局部改词确认态（`cyime_sentence_edit`）会由 C++ 层将 [preedit] 格式化为纯拼音（不含汉字前缀），
 * 若不校验而直接 `prefix + preedit.removePrefix(prefix)`，会把整句汉字硬贴在纯拼音前造成重复残留。
 */
internal fun resolveMergedPreeditPrefix(
    preedit: String,
    confirmed: Int,
    prefix: String,
): Pair<Int, String> = if (prefix.isNotEmpty() && preedit.startsWith(prefix)) {
    confirmed to prefix
} else {
    0 to ""
}

/**
 * 编辑条上显示的编码：在自动分割处插分隔符（默认空格，开启「拼音用分词号分隔」时为 '；只显示，不占退格删除）。
 * [rawOffset]、[displayOffset] 在显示位置和编辑缓冲位置之间换算；
 * 光标在自动分割上时画在分隔符前面，紧贴前一个字母（退格删的就是它）。
 */
internal class PreeditEditorText(code: String, breaks: List<Int>, separator: Char = ' ') {
    val text: String
    private val raws: IntArray
    init {
        val at = breaks.toHashSet()
        val shown = StringBuilder(code.length + breaks.size)
        val map = ArrayList<Int>(code.length + breaks.size + 1).apply { add(0) }
        var keys = 0
        code.forEachIndexed { index, c ->
            if (c != '\'' && keys in at && shown.isNotEmpty() && shown.last() != '\'' && shown.last() != ' ') {
                shown.append(separator); map.add(index)
            }
            shown.append(c); map.add(index + 1)
            if (c != '\'') keys++
        }
        text = shown.toString()
        raws = map.toIntArray()
    }
    fun rawOffset(display: Int): Int = raws[display.coerceIn(0, raws.lastIndex)]
    fun displayOffset(raw: Int): Int = raws.indexOfFirst { it >= raw }.let { if (it < 0) raws.lastIndex else it }
}
