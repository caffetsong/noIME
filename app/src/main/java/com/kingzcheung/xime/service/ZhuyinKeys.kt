package com.kingzcheung.xime.service

/**
 * 注音（大千）键：键帽是注音符号，cyime_zhuyin 方案的拼写是大千式键盘的 ASCII 键码（ㄅ=1 ㄆ=q ㄇ=a …）。
 * 声调 ˊˇˋ˙ 是 6 3 4 7，第一声是空格。
 */
internal object ZhuyinKeys {
    private const val SYMBOLS = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙㄧㄨㄩㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦˊˇˋ˙"
    private const val CODES = "1qaz2wsxedcrfv5tgbyhnujm8ik,9ol.0p;/-6347"
    private const val TONES = " 6347"

    /** 注音符号的大千键码；不是注音符号返回 null。 */
    fun code(key: String): Char? = key.singleOrNull()?.let { SYMBOLS.indexOf(it) }?.takeIf { it >= 0 }?.let(CODES::get)

    fun isTone(code: Char): Boolean = code in TONES

    /** 注音方案的输入里会有的键码：大千键、声调（空格是第一声）和分隔符。 */
    fun isCode(code: Char): Boolean = code in CODES || code in TONES || code == '\''

    /**
     * 编码条上的大千键码换回注音符号：打到第三四个音节以后，Rime 常把还没并进整句的那段按键码原样接在后面
     * （ㄨㄛˇ ㄇㄣ˙ ㄒㄧㄢˋy、…ㄗㄞˋfm4），用户看到一串字母数字（yuzlyn 12-01）。只换这段尾巴：它和 [input]
     * （Rime 收到的大千键码）的结尾一模一样；前面已经转好的部分不动，选好的词里带小写字母或数字（T恤、3D）照原样显示。
     * 空格和别的字符不动。同 2.0 的 ZhuyinKeys.displayPreedit。
     */
    fun displayPreedit(preedit: String, input: String): String {
        var tail = 0
        while (tail < preedit.length && tail < input.length &&
            preedit[preedit.length - 1 - tail] == input[input.length - 1 - tail]) tail++
        if (tail == 0) return preedit
        return buildString(preedit.length) {
            append(preedit, 0, preedit.length - tail)
            for (c in preedit.substring(preedit.length - tail)) {
                val i = CODES.indexOf(c)
                append(if (i >= 0) SYMBOLS[i] else c)
            }
        }
    }

    /**
     * 实体键盘上不是字母的大千键：数字行和 , . / ; -（ㄅㄉˇˋㄓˊ˙ㄚㄞㄢ、ㄝㄡㄥㄤㄦ）。字母键本来就交给 Rime。
     * 实体键盘照大千键位打（jp4wu = ㄨㄣˋㄊㄧ 問題），这些键不能当选候选、翻页或标点。
     */
    fun isHardwareSymbolCode(key: String): Boolean = key.length == 1 && key[0] in "1234567890,./;-"

    /**
     * 屏幕键盘打字中按回车是不是上屏高亮的候选（同实体键盘回车、Rime 注音、Gboard 注音）：注音、在打字、有候选。
     * 没有候选（方案没转出来）时照旧上屏屏上的注音符号，见 rawCompositionCommitText。
     */
    fun enterSelectsCandidate(zhuyin: Boolean, composing: Boolean, candidateCount: Int): Boolean =
        zhuyin && composing && candidateCount > 0

    /**
     * 实体键盘 Shift+数字 / Ctrl+数字（第 [index] 个，从 0 起）要不要拿来选：打字中选候选（用户 11-22）；
     * 没在打字但出着联想、有第 N 个时选联想（新酷音的习惯，注音用户 11-29：联想没法用键盘选，Shift+1 打出！）。
     * 别的时候不接：Shift+数字照旧打标点，Ctrl+数字照旧交给应用。
     */
    fun chordSelects(index: Int, composing: Boolean, associationCount: Int): Boolean =
        composing || index < associationCount

    /** 按下时还在打字、轮到处理时字已经上屏的 Shift/Ctrl+数字：没选中联想时 Shift+数字照旧打标点。 */
    fun chordTypesPunctuation(pickedAssociation: Boolean, shift: Boolean): Boolean = !pickedAssociation && shift

    /** 声调只跟在音节后面：没打字、刚打过声调或分隔符时不收。 */
    fun takesTone(input: String): Boolean = input.isNotEmpty() && input.last() !in TONES && input.last() != '\''

    /**
     * 注音键盘「对齐排列」开关（默认关 = 现在的大千交错排法）。#271/#272 和注音用户 yuzlyn 11-26 要的 Gboard「直线型」：
     * 四排注音键上下对齐成 10 列（ㄅㄆㄇㄈ 一竖排），第一排末尾的 ㄦ 和删除键挪到最下面一排空格右边。
     * 只换屏幕键盘的摆法，键码、方案、实体键盘都不变。
     */
    const val ALIGNED_LAYOUT_KEY = "zhuyin_aligned_layout"

    /** 对齐排列时挪到底排的键（大千第一排第 11 个，键码 -）。 */
    const val ALIGNED_BOTTOM_KEY = "ㄦ"

    /** 对齐排列的四排注音键：去掉 ㄦ，每排 10 个，同一列上下对齐。 */
    fun alignedRows(rows: List<List<String>>): List<List<String>> =
        rows.map { row -> row.filterNot { it == ALIGNED_BOTTOM_KEY } }

    /**
     * 对齐排列时底排多出的两个键（ㄦ、删除）各占的份数：一个标点键宽，同 Gboard 直线型。
     * 空格让出这两键的宽度；空格右边的句号键这时不放（句号在逗号键上滑、长按里都有），免得空格太短。
     */
    const val ALIGNED_BOTTOM_KEY_WEIGHT = 1f

    /** 参与邻键纠错的 37 个注音符号键的大千键码（声调键不纠，也不拿来替换）。 */
    private val CORRECTED_CODES: Set<Char> = CODES.filterNot { it in TONES }.toSet()

    /**
     * 注音邻键纠错（yuzlyn 12-01：ㄋㄢˊㄙㄥ 打错一个键出不了「難用」，Gboard 出）：屏幕注音键盘量出来的键位，
     * 按大千键码编成引擎的邻键表，和 26 键全拼一样由 librime 的 NearSearchCorrector 按位置纠一个键。
     * 键码里有 ;（ㄤ），条目用换行分隔。没开「邻键纠错」、实体键盘时不交（KeyboardLayout、ImeKeyRouter）。
     */
    val neighborGeometry = com.kingzcheung.xime.keyboard.SpellingKeyGeometry(
        code = { key -> code(key)?.takeIf { it in CORRECTED_CODES } },
        encode = { keys -> com.kingzcheung.xime.keyboard.encodeKeyNeighbors(keys, CORRECTED_CODES, "\n") },
    )
}
