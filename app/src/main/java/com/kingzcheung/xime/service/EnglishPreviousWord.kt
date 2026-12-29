package com.kingzcheung.xime.service

/**
 * 正在打的词前面紧挨着的那个词（I'm fime 里的 I'm），拼错纠正按它排（association/TypoCorrection.kt 原则 4）。
 * 光标前要是「前一个词 + 空格 + 正在打的词」才算；中间隔着句号、换行、别的符号，或前面不是字母词时为 null（当句首）。
 */
internal object EnglishPreviousWord {
    /** 读光标前多少字（正在打的词之外）。 */
    const val SPAN = 48

    fun before(textBeforeCursor: String, pending: String): String? {
        if (!textBeforeCursor.endsWith(pending)) return null
        val head = textBeforeCursor.dropLast(pending.length)
        if (head.isEmpty() || head.last() != ' ') return null
        val trimmed = head.trimEnd(' ')
        if (trimmed.isEmpty()) return null
        var start = trimmed.length
        while (start > 0 && (trimmed[start - 1].isLetter() || trimmed[start - 1] == '\'' || trimmed[start - 1] == '’')) start--
        val word = trimmed.substring(start)
        if (word.isEmpty() || word.none { it.isLetter() }) return null
        // 词前面紧贴着别的符号（e-mail、#tag）不算一个独立的词。
        if (start > 0 && !trimmed[start - 1].isWhitespace() && trimmed[start - 1] !in "\"(“‘") return null
        return word
    }
}
