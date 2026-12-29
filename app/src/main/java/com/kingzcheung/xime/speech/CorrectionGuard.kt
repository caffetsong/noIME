package com.kingzcheung.xime.speech

import kotlin.math.abs
import kotlin.math.max

/**
 * 宿主侧语音文本校正安全门禁（#919 §6.2）：
 * 在线模型没有听到原始录音，可能擅自改写数字/金额/日期、删掉否定词、翻译、扩写或输出解释性格式。
 * 任一安全检查未通过时拒绝候选结果，保留本地识别原文。
 */
object CorrectionGuard {
    private const val MAX_TRANSCRIPT_CHARS = 512
    private const val LONG_NORMALIZED_EDIT_LIMIT = 0.15

    private val URL_REGEX = Regex("(?i)https?://[^\\s，。！？、；：\"'<>()（）\\[\\]]+")
    private val EMAIL_REGEX = Regex("(?i)[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}")
    private val CODE_TOKEN_REGEX = Regex(
        "(?:[A-Za-z0-9]+(?:[_/\\\\:@#$]|::|->)[A-Za-z0-9_./\\\\:@#$-]*)|" +
            "(?:[A-Za-z]+\\d+[A-Za-z0-9._-]*)|" +
            "(?:\\b[a-z]+[A-Z][A-Za-z0-9]*\\b)"
    )
    private val ARABIC_NUMBER_REGEX = Regex("\\d+(?:[.,:/-]\\d+)*")
    private val EN_WORD_REGEX = Regex("[A-Za-z]+(?:'[A-Za-z]+)?")
    private val JA_NEGATION_REGEX = Regex("ない|なかっ|ません|ず|ぬ|まい")

    private const val CJK_NUMERALS = "零〇一二两三四五六七八九十百千万萬亿億壹贰叁肆伍陆柒捌玖拾佰仟"
    private const val CURRENCY_CHARS = "$¥￥€£₩"
    private const val ZH_NEGATION_CHARS = "不没别勿未非无莫毋甭"

    private val EN_NEGATION_WORDS = setOf(
        "no", "not", "never", "none", "neither", "nor", "without", "cannot",
        "cant", "dont", "doesnt", "didnt", "wont", "wouldnt", "shouldnt", "couldnt",
        "isnt", "arent", "wasnt", "werent", "hasnt", "havent", "hadnt", "mustnt", "neednt",
    )

    private val WRAPPER_PREFIXES = listOf(
        "corrected:", "correction:", "transcript:", "output:", "result:",
        "here is", "here's", "sure,", "sure!", "i cannot", "i can't", "sorry,", "as an ai",
        "修正：", "修正:", "校正：", "校正:", "修改后：", "修改后:",
        "修正后：", "修正后:", "校正后：", "校正后:", "结果：", "结果:",
        "原文：", "原文:", "以下是", "抱歉", "对不起", "作为ai", "作为人工智能",
        "修正後：", "修正後:", "訂正：", "訂正:", "申し訳",
    )

    private val QUOTE_PAIRS = listOf(
        '"' to '"',
        '\'' to '\'',
        '“' to '”',
        '‘' to '’',
        '「' to '」',
        '『' to '』',
    )

    fun accept(original: String, candidate: String): Boolean {
        val orig = original.trim()
        val cand = candidate.trim()
        if (orig.isEmpty() || cand.isEmpty()) return false
        if (orig.length > MAX_TRANSCRIPT_CHARS || cand.length > MAX_TRANSCRIPT_CHARS) return false
        if (cand.any { it == '\u0000' || (it.isISOControl() && it != '\n' && it != '\t') }) return false
        if (cand == orig) return true

        // 1. 禁止单行变多行、Markdown 块、列表头、解释前缀或凭空包一层引号
        if (cand.count { it == '\n' } > orig.count { it == '\n' }) return false
        if (hasDisallowedFormattingOrWrapper(orig, cand)) return false

        // 2. 禁止改变 URL、邮箱及带符号/驼峰的代码标识符
        if (extractMatches(URL_REGEX, orig) != extractMatches(URL_REGEX, cand)) return false
        if (extractMatches(EMAIL_REGEX, orig).map { it.lowercase() } !=
            extractMatches(EMAIL_REGEX, cand).map { it.lowercase() }
        ) return false
        if (extractMatches(CODE_TOKEN_REGEX, orig) != extractMatches(CODE_TOKEN_REGEX, cand)) return false

        // 3. 禁止改变数字、金额、日期与货币符号
        if (!preservesNumbersAndAmounts(orig, cand)) return false

        // 4. 禁止改变中/英/日否定表达
        if (!preservesNegations(orig, cand)) return false

        // 5. 禁止明显语种或文字体系漂移（例如翻译成外语）
        if (!preservesScriptProfile(orig, cand)) return false

        // 5b. 禁止删掉或残缺改写原有英文词/专有名词（如 Gemini Claude → Germanymanclo / Codex → Cex）
        if (!preservesLatinWords(orig, cand)) return false

        // 6. 限制大幅扩写/缩写与归一化编辑距离
        return withinEditBudget(orig, cand)
    }

    private fun preservesLatinWords(orig: String, cand: String): Boolean {
        val rawOrig = extractMatches(EN_WORD_REGEX, orig)
        if (rawOrig.isEmpty()) return true
        val rawCand = extractMatches(EN_WORD_REGEX, cand)
        val origWords = dedupAdjacentWords(rawOrig.map { it.lowercase() })
        val candWords = dedupAdjacentWords(rawCand.map { it.lowercase() })
        val origSig = origWords.filter { it.length >= 3 }
        if (origSig.isEmpty()) return true
        if (candWords.isEmpty()) return false

        val l1 = origWords.sumOf { it.length }
        val l2 = candWords.sumOf { it.length }
        // 多词英文被粘连成一个单 token（如 Gemini Claude → Germanymanclo），除非确属原词拼合（如 why fi / geminicloude）
        if (origWords.size >= 2 && candWords.size == 1 && (origSig.size >= 2 || l1 >= 7)) {
            val joined = origWords.joinToString("")
            val cpJoined = toCodePoints(joined)
            val cpCand = toCodePoints(candWords[0])
            if (levenshtein(cpJoined, cpCand) > maxOf(1, joined.length / 4)) return false
        }

        // 每个较长英文词（>= 4 字母，如 Codex / Gemini / Claude）必须在候选中有保留或高相似拼写修正，不能被删掉或砍短
        val candJoinedPairs = (0 until candWords.size - 1).map { candWords[it] + candWords[it + 1] }
        val allCandTargets = candWords + candJoinedPairs
        for (ow in origWords) {
            if (ow.length < 4) continue
            val owCp = toCodePoints(ow)
            val maxEdits = maxOf(1, ow.length / 3)
            val matched = allCandTargets.any { cw ->
                cw == ow || (cw.length >= ow.length - 1 && levenshtein(owCp, toCodePoints(cw)) <= maxEdits)
            }
            if (!matched) return false
        }
        if (l2 + 2 < l1 && candWords.size < origWords.size) return false
        return true
    }

    private fun dedupAdjacentWords(words: List<String>): List<String> {
        if (words.size <= 1) return words
        val out = ArrayList<String>(words.size)
        for (w in words) if (out.isEmpty() || out.last() != w) out.add(w)
        return out
    }

    private fun hasDisallowedFormattingOrWrapper(orig: String, cand: String): Boolean {
        for (marker in listOf("```", "**", "__", "`")) {
            if (cand.contains(marker) && !orig.contains(marker)) return true
        }
        for (prefix in listOf("# ", "## ", "### ", "- ", "* ", "> ")) {
            if (cand.startsWith(prefix) && !orig.startsWith(prefix)) return true
        }
        val lowerOrig = orig.lowercase()
        val lowerCand = cand.lowercase()
        for (prefix in WRAPPER_PREFIXES) {
            if (lowerCand.startsWith(prefix) && !lowerOrig.startsWith(prefix)) return true
        }
        if (cand.length >= 2) {
            val wrappedCand = QUOTE_PAIRS.any { (l, r) -> cand.first() == l && cand.last() == r }
            val wrappedOrig = orig.length >= 2 && QUOTE_PAIRS.any { (l, r) -> orig.first() == l && orig.last() == r }
            if (wrappedCand && !wrappedOrig) return true
        }
        return false
    }

    private fun preservesNumbersAndAmounts(orig: String, cand: String): Boolean {
        if (extractMatches(ARABIC_NUMBER_REGEX, orig) != extractMatches(ARABIC_NUMBER_REGEX, cand)) return false
        if (orig.filter { it in CJK_NUMERALS } != cand.filter { it in CJK_NUMERALS }) return false
        if (orig.filter { it in CURRENCY_CHARS } != cand.filter { it in CURRENCY_CHARS }) return false
        return true
    }

    private fun preservesNegations(orig: String, cand: String): Boolean {
        if (orig.filter { it in ZH_NEGATION_CHARS } != cand.filter { it in ZH_NEGATION_CHARS }) return false
        if (extractEnglishNegations(orig) != extractEnglishNegations(cand)) return false
        if ((orig.any(::isKana) || cand.any(::isKana)) &&
            extractMatches(JA_NEGATION_REGEX, orig) != extractMatches(JA_NEGATION_REGEX, cand)
        ) {
            return false
        }
        return true
    }

    private fun extractEnglishNegations(text: String): List<String> =
        EN_WORD_REGEX.findAll(text).mapNotNull { match ->
            val word = match.value.lowercase()
            when {
                word.endsWith("n't") -> "not"
                word in EN_NEGATION_WORDS -> if (word == "cannot" || word.endsWith("nt") && word != "without") "not" else word
                else -> null
            }
        }.toList()

    private data class ScriptCounts(val cjk: Int, val kana: Int, val latin: Int, val hangul: Int, val otherAlpha: Int) {
        val total: Int get() = cjk + kana + latin + hangul + otherAlpha
        val dominant: Int
            get() = when {
                cjk == maxOf(cjk, kana, latin, hangul, otherAlpha) && cjk > 0 -> 1
                kana == maxOf(cjk, kana, latin, hangul, otherAlpha) && kana > 0 -> 2
                latin == maxOf(cjk, kana, latin, hangul, otherAlpha) && latin > 0 -> 3
                hangul == maxOf(cjk, kana, latin, hangul, otherAlpha) && hangul > 0 -> 4
                otherAlpha > 0 -> 5
                else -> 0
            }
    }

    private fun countScripts(text: String): ScriptCounts {
        var cjk = 0
        var kana = 0
        var latin = 0
        var hangul = 0
        var otherAlpha = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when {
                isCjk(cp) -> cjk++
                isKanaCodePoint(cp) -> kana++
                isHangul(cp) -> hangul++
                cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in 0x00C0..0x024F -> latin++
                Character.isLetter(cp) -> otherAlpha++
            }
            i += Character.charCount(cp)
        }
        return ScriptCounts(cjk, kana, latin, hangul, otherAlpha)
    }

    private fun preservesScriptProfile(orig: String, cand: String): Boolean {
        val o = countScripts(orig)
        val c = countScripts(cand)
        if (o.total > 0 && c.total == 0) return false
        if ((o.cjk > 0) != (c.cjk > 0)) return false
        if ((o.kana > 0) != (c.kana > 0)) return false
        if ((o.latin > 0) != (c.latin > 0)) return false
        if ((o.hangul > 0) != (c.hangul > 0)) return false
        if ((o.otherAlpha > 0) != (c.otherAlpha > 0)) return false
        if (o.dominant != 0 && c.dominant != o.dominant) return false
        return true
    }

    private fun withinEditBudget(orig: String, cand: String): Boolean {
        val rawOrig = toCodePoints(orig)
        val rawCand = toCodePoints(cand)
        val maxRaw = max(rawOrig.size, rawCand.size)
        if (cand.length > orig.length + max(4, (orig.length * 0.25).toInt())) return false
        if (cand.length < (orig.length * 0.7).toInt()) return false

        val contentOrig = toContentCodePoints(orig)
        val contentCand = toContentCodePoints(cand)
        if (contentOrig.isEmpty() || contentCand.isEmpty()) return false

        val maxLen = max(contentOrig.size, contentCand.size)
        val lenDiff = abs(contentOrig.size - contentCand.size)
        val allowedLenDiff = when {
            maxLen <= 1 -> 0
            maxLen <= 6 -> 1
            maxLen <= 13 -> 2
            else -> (maxLen * LONG_NORMALIZED_EDIT_LIMIT).toInt()
        }
        if (lenDiff > allowedLenDiff) return false

        val contentEdits = levenshtein(contentOrig, contentCand)
        if (contentEdits == 0) {
            val rawEdits = levenshtein(rawOrig, rawCand)
            return rawEdits <= max(2, (maxRaw * LONG_NORMALIZED_EDIT_LIMIT).toInt())
        }
        return when {
            maxLen <= 1 -> false
            maxLen <= 6 -> contentEdits <= 1
            maxLen <= 13 -> contentEdits <= 2
            else -> contentEdits <= 24 && contentEdits.toDouble() / maxLen <= LONG_NORMALIZED_EDIT_LIMIT
        }
    }

    private fun extractMatches(regex: Regex, text: String): List<String> =
        regex.findAll(text).map { it.value }.toList()

    private fun toCodePoints(text: String): IntArray {
        val out = IntArray(text.codePointCount(0, text.length))
        var idx = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            out[idx++] = cp
            i += Character.charCount(cp)
        }
        return out
    }

    private fun toContentCodePoints(text: String): IntArray {
        val tmp = IntArray(text.codePointCount(0, text.length))
        var count = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isWhitespace(cp) && !isIgnorablePunctuation(cp)) {
                tmp[count++] = cp
            }
            i += Character.charCount(cp)
        }
        return tmp.copyOf(count)
    }

    private fun isIgnorablePunctuation(cp: Int): Boolean {
        val type = Character.getType(cp)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    internal fun levenshtein(a: IntArray, b: IntArray): Int {
        if (a.contentEquals(b)) return 0
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var curr = IntArray(b.size + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            val ai = a[i]
            for (j in b.indices) {
                val cost = if (ai == b[j]) 0 else 1
                curr[j + 1] = minOf(
                    curr[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + cost,
                )
            }
            val swap = prev
            prev = curr
            curr = swap
        }
        return prev[b.size]
    }

    private fun isCjk(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2A6DF

    private fun isKana(ch: Char): Boolean = isKanaCodePoint(ch.code)

    private fun isKanaCodePoint(cp: Int): Boolean =
        cp in 0x3040..0x309F || cp in 0x30A0..0x30FF || cp in 0xFF66..0xFF9F

    private fun isHangul(cp: Int): Boolean =
        cp in 0xAC00..0xD7A3 || cp in 0x1100..0x11FF || cp in 0x3130..0x318F
}
