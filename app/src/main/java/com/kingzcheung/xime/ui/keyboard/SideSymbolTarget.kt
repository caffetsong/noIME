package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.KeysConfigHelper

/**
 * 「按键符号」中按位置设置第二输入的固定栏。每个位置可填一个符号或一个短语。
 * [slots] 为固定格数（手写侧栏 3 格、展开栏 6 格）；null 表示可增删、超出时键盘侧滚动。
 */
enum class SideSymbolTarget(val key: String, val label: String, val where: String, val slots: Int?, val vertical: Boolean) {
    T9("t9", "九键侧栏", "九键左侧一列，空闲时显示", null, true),
    STROKE("stroke", "笔画侧栏", "笔画键盘左侧一列", null, true),
    HANDWRITING("handwriting", "手写侧栏", "手写键盘右侧删除键下方三格", 3, true),
    HANDWRITING_ROW("handwriting_row", "手写展开栏", "全屏手写底部删除键左边一排", 6, false),
    COMMON("common", "常用符号栏", "符号键盘「常用」页最前面", null, false),
    /** 26 键、14 键字母上方的一排（「键盘布局 → 数字行」打开，默认关）；格数不限，所有格平分这一排。 */
    NUMBER_ROW("number_row", "数字行", "字母上方一排，在「键盘布局」里打开", null, false),
    /** 数字键盘左侧一列（用户 11-09：原来固定 + - * /，不能改、不能滑）；多于四格时上下滑。 */
    NUMBER("number", "数字侧栏", "数字键盘左侧一列，多于 4 格时上下滑", null, true);

    val prefKey: String get() = "side_symbols_$key"

    /** 未设置时键盘使用的默认内容（九键、笔画来自 xime.yaml）。 */
    fun defaults(): List<String> = when (this) {
        T9 -> KeysConfigHelper.getT9SideSymbols()
        STROKE -> KeysConfigHelper.getStrokeSideSymbols()
        HANDWRITING -> listOf("？", "，", "。")
        HANDWRITING_ROW -> listOf("；", "：", "！", "？", "，", "。")
        COMMON -> emptyList()
        NUMBER_ROW -> NUMBER_ROW_DEFAULT
        NUMBER -> NUMBER_SIDE_DEFAULT
    }

    /**
     * 没自己设置过的栏，默认的标点跟着全角/半角换（GitHub 620：九键侧栏切到半角还是出「，」）：
     * 有两种写法的按当前宽度出，和 26 键角标「跟随全角半角」同一张对照表；换完重复的（“ ” 半角都是 "）只留一个。
     * 自己设置的照填的出；常用符号栏、数字行、数字侧栏是数字和运算符，不换。
     */
    fun defaults(full: Boolean): List<String> =
        if (!followsWidth) defaults() else defaults().map { com.kingzcheung.xime.settings.QwertySwipeSymbols.width(it, full) }.distinct()

    private val followsWidth: Boolean get() = this == T9 || this == STROKE || this == HANDWRITING || this == HANDWRITING_ROW

    /** 旧的共用快捷符号列表只给原来那几条栏兜底；数字行、数字侧栏是新栏，没单独设置就用自己的默认，不能被它顶掉。 */
    val usesLegacyList: Boolean get() = this != NUMBER_ROW && this != NUMBER

    /** 键盘实际显示的内容：固定格数的栏位不足时用默认补齐，多出的截掉。 */
    fun resolve(custom: List<String>?, full: Boolean = true): List<String> = slots?.let { n ->
        val own = custom.orEmpty().take(n)
        own + defaults(full).drop(own.size).take(n - own.size)
    } ?: (custom ?: defaults(full))

    companion object {
        val NUMBER_ROW_DEFAULT = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        /** 数字键盘左栏默认的四个运算符，和改动前一样。 */
        val NUMBER_SIDE_DEFAULT = listOf("+", "-", "*", "/")

        /**
         * 存的一行就是一格，原样读出（用户 11-22：九键侧栏填「, 」，后面的空格被吞了）：不去前后空格，
         * 只丢掉完全空的行（结尾换行、删空的格）。以前保存时已经去过空格，旧数据读出来和原来一样。
         */
        fun parse(raw: String?): List<String>? = raw?.lines()?.map { it.removeSuffix("\r") }?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }

        /** 小框里写的一格：原样保留空格，只去掉换行（一行一格，换行会把一格拆成两格）。 */
        fun cellText(draft: String): String = draft.filter { it != '\n' && it != '\r' }
    }
}
