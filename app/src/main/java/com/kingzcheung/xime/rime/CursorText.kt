package com.kingzcheung.xime.rime

/**
 * 交给引擎的「光标两边的字」：前文，光标后面紧跟着汉字时再接 [AFTER] 和那些字（2026-12-26）。
 *
 * 回头改句子中间的一个词，以前引擎只看光标前面，删掉错的重打，出来的多半还是刚删掉的那个。
 * 两边放在一个字符串里走同一条路，按下先算、抬手核对时自然一起比（[RimeEngine] 的 firstKeyTag）。
 * 后面不是汉字（标点、空格、换行、英文，或者没有字）时不接，字符串和以前一样。
 * 刚在光标处删掉的字（service.RemovedText）再接一段：原样重打时，想要的多半不是它。
 */
internal object CursorText {
    const val AFTER = '\u001c'
    /** 引擎最多读这么多（t9_sentence_scorer.cc kAfterChars）。 */
    const val AFTER_CHARS = 8

    fun join(before: String?, after: CharSequence?, removed: CharSequence? = null): String? {
        if (before == null) return null
        val follows = after?.takeIf(::startsWithHan)
        // 引擎拿它和候选比开头：只留打头的汉字。
        val gone = removed?.let(::leadingHan)?.takeIf { it.isNotEmpty() }
        return when {
            gone != null -> before + AFTER + (follows ?: "") + AFTER + gone
            follows != null -> before + AFTER + follows
            else -> before
        }
    }

    private fun leadingHan(text: CharSequence): String {
        var end = 0
        while (end < text.length) {
            val code = Character.codePointAt(text, end)
            if (!isHan(code)) break
            end += Character.charCount(code)
        }
        return text.substring(0, end)
    }

    private fun startsWithHan(text: CharSequence) = text.isNotEmpty() && isHan(Character.codePointAt(text, 0))
    private fun isHan(code: Int) = code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code == 0x3007

    fun before(text: String): String = text.substringBefore(AFTER)
    fun after(text: String): String? = text.split(AFTER).getOrNull(1)?.takeIf { it.isNotEmpty() }
    fun removed(text: String): String? = text.split(AFTER).getOrNull(2)?.takeIf { it.isNotEmpty() }

    /** 刚选好的 [chosen] 接在光标前面，后面的字不变；删掉的那个已经换上新的了，不再带着。 */
    fun append(text: String, chosen: String): String =
        (before(text) + chosen).let { join(it, after(text)) ?: it }
}
