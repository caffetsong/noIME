package com.kingzcheung.xime.tts

/** 朗读前对文字做的事：有没有能读的字、猜语言、按句切段。纯函数。 */
object SpeechText {
    /** 有没有字母或数字（只有空白和标点不算能读）。 */
    fun hasSpeakable(text: CharSequence): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (Character.isLetterOrDigit(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * 按字猜语言：有假名就是日语（汉字再多也是，中文里几乎不会出现假名）；韩文字母比汉字多是韩语；
     * 有汉字是中文；只有拉丁字母是英语；都没有给 null（引擎默认）。
     */
    fun guessLanguage(text: CharSequence): String? {
        var kana = 0
        var hangul = 0
        var han = 0
        var latin = 0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.HANGUL -> hangul++
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.LATIN -> if (Character.isLetter(cp)) latin++
                else -> {}
            }
            i += Character.charCount(cp)
        }
        return when {
            kana > 0 && kana * 10 >= kana + han -> "ja"
            hangul > 0 && hangul >= han + kana -> "ko"
            han + kana > 0 -> "zh"
            latin > 0 -> "en"
            else -> null
        }
    }

    private const val SENTENCE_END = "。！？!?；;…\n"
    private const val SOFT_BREAK = "，,、：: \t"

    /**
     * 按句切成每段不超过 [max] 个字符的几段：先在句末断，一句太长再在逗号、空格处断，还不行硬切（不切开一个字）。
     * 段短一些引擎出声更快；去掉只有标点和空白的段。
     */
    fun chunks(text: String, max: Int): List<String> {
        require(max >= 8) { "max 太小：$max" }
        val sentences = splitAfter(text) { i -> isSentenceEnd(text, i) }
        val out = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            val piece = current.toString().trim()
            if (hasSpeakable(piece)) out += piece
            current.setLength(0)
        }
        for (sentence in sentences) {
            if (sentence.length > max) {
                flush()
                for (part in splitLong(sentence, max)) {
                    if (current.length + part.length > max) flush()
                    current.append(part)
                }
                continue
            }
            if (current.length + sentence.length > max) flush()
            current.append(sentence)
        }
        flush()
        return out
    }

    private fun isSentenceEnd(text: String, i: Int): Boolean {
        val c = text[i]
        if (c in SENTENCE_END) return true
        // 英文句号后面跟空白才算句末，免得把 3.14、a.b.c 切开。
        return c == '.' && (i + 1 == text.length || text[i + 1].isWhitespace())
    }

    private fun splitLong(sentence: String, max: Int): List<String> {
        val soft = splitAfter(sentence) { i -> sentence[i] in SOFT_BREAK }
        val out = ArrayList<String>()
        for (piece in soft) {
            var rest = piece
            while (rest.length > max) {
                var cut = max
                // 不把一个字的两半（代理对）切开。
                if (Character.isHighSurrogate(rest[cut - 1])) cut--
                out += rest.substring(0, cut)
                rest = rest.substring(cut)
            }
            if (rest.isNotEmpty()) out += rest
        }
        return out
    }

    private inline fun splitAfter(text: String, isBreak: (Int) -> Boolean): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (isBreak(i)) {
                out += text.substring(start, i + 1)
                start = i + 1
            }
        }
        if (start < text.length) out += text.substring(start)
        return out
    }
}
