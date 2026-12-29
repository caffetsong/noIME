package com.kingzcheung.xime.speech

import android.content.Context

/**
 * 第三阶段（Qwen3-ASR 0.6B）深度精修把关器：
 * 1. 拦截自回归模型在静音、底噪或长尾片段偶发的重复循环幻觉（连续 3 次以上重复短语或 5 连同字）；
 * 2. 拦截异常提前结束导致的严重截断（第二阶段已有完整长句而第三阶段字数跌破 45%）；
 * 3. 复用 [SecondPassGate] 保护第二阶段已识别出的有效英文术语与高概率中文词组，同时放行 Qwen3-ASR 对跨词英文术语和长上下文语义的真实升级。
 */
internal class ThirdPassGate(
    private val secondPassGate: SecondPassGate? = null,
) {
    data class Decision(
        val text: String,
        val upgraded: Boolean,
        val rejectReason: String? = null,
    )

    fun refine(stage2Text: String, stage3Raw: String): Decision {
        val s2 = stage2Text.trim()
        val s3 = cleanQwen3Text(stage3Raw)
        if (s3.isEmpty()) {
            // 初稿只是一个很短的英文词（SenseVoice 在底噪上常认出的 "I." "The." "Yeah."），精修什么也没听到：当噪声去掉。
            if (isNoiseWord(s2)) return Decision("", upgraded = true, rejectReason = null)
            return Decision(s2, upgraded = false, rejectReason = "empty")
        }
        if (s2.isEmpty()) {
            return if (hasRepetitionHallucination(s3, baseline = "")) {
                Decision("", upgraded = false, rejectReason = "repetition")
            } else {
                Decision(s3, upgraded = true)
            }
        }
        if (hasRepetitionHallucination(s3, baseline = s2)) {
            return Decision(s2, upgraded = false, rejectReason = "repetition")
        }
        if (isSeverelyTruncated(s2, s3)) {
            return Decision(s2, upgraded = false, rejectReason = "truncated")
        }
        val s3Numbers = alignNumbersToDraft(s2, s3)
        val merged = secondPassGate?.merge(s2, s3Numbers)?.trim().orEmpty().ifEmpty { s3Numbers }
        return Decision(
            text = merged,
            upgraded = merged != s2,
            rejectReason = if (merged == s2 && s3 != s2) "gate_kept_stage2" else null,
        )
    }

    companion object {
        private val PUNCT_OR_SPACE = Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）《》【】—…]")

        fun forContext(context: Context): ThirdPassGate =
            ThirdPassGate(SecondPassGate.forContext(context))

        private val NOISE_WORD = Regex("^[A-Za-z]{1,5}[.!?。！？]?$")

        /** 单个不超过 5 个字母的英文词（可带句末标点）。 */
        internal fun isNoiseWord(text: String): Boolean = NOISE_WORD.matches(text.trim())

        internal fun contentUnits(text: String): List<String> {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return emptyList()
            val out = ArrayList<String>(cleaned.length)
            var i = 0
            while (i < cleaned.length) {
                val ch = cleaned[i]
                when {
                    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' -> {
                        val start = i
                        i++
                        while (i < cleaned.length && (cleaned[i] in 'A'..'Z' || cleaned[i] in 'a'..'z' || cleaned[i] in '0'..'9')) {
                            i++
                        }
                        out += cleaned.substring(start, i).lowercase()
                    }
                    PUNCT_OR_SPACE.matches(ch.toString()) -> i++
                    else -> {
                        out += ch.toString()
                        i++
                    }
                }
            }
            return out
        }

        private const val CN_NUMERALS = "零〇一二三四五六七八九十百千万亿两点"
        private val DIGITS_WHOLE = Regex("[0-9][0-9.,:]*%?")
        private val CN_NUMBER_WHOLE = Regex("(百分之)?[$CN_NUMERALS]+")
        private val CN_RUN_TAIL = Regex("[$CN_NUMERALS]+$")
        private val CN_RUN_HEAD = Regex("^[$CN_NUMERALS]+")
        private val DIGIT_RUN_TAIL = Regex("[0-9][0-9.,:]*%?$")
        private val DIGIT_RUN_HEAD = Regex("^[0-9][0-9.,:]*%?")
        private const val MAX_ALIGN_CHARS = 600

        /**
         * Qwen3-ASR 把数字写成汉字（「二零一一年八月」），初稿 SenseVoice 带 ITN 写成「2011年8月」。精修后数字写法突然变掉，
         * 用户会以为精修改错了，所以在两遍按字对齐后，只有初稿同一位置是阿拉伯数字、精修那一段整段是汉字数字时，
         * 才换回初稿的写法；数字前后紧挨着别的汉字数字时不动（初稿「9十几」这种半截写法不跟）。只改写法，不改内容。
         */
        internal fun alignNumbersToDraft(draft: String, refined: String): String {
            if (draft.none { it in '0'..'9' } || refined.none { it in CN_NUMERALS }) return refined
            if (draft.length > MAX_ALIGN_CHARS || refined.length > MAX_ALIGN_CHARS) return refined
            val n = draft.length
            val m = refined.length
            val lcs = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    lcs[i][j] = if (draft[i] == refined[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
                }
            }
            val out = StringBuilder(m + 8)
            var i = 0
            var j = 0
            var gapA = 0
            var gapB = 0
            fun flushGap(endA: Int, endB: Int) {
                val ga = draft.substring(gapA, endA)
                val gb = refined.substring(gapB, endB)
                val prev = if (gapB > 0) refined[gapB - 1] else ' '
                val next = if (endB < m) refined[endB] else ' '
                // 「点」可以是钟点（3点），不算数字的一部分
                val touchesNumeral = (prev != '点' && prev in CN_NUMERALS) || (next != '点' && next in CN_NUMERALS)
                out.append(if (touchesNumeral) gb else convertNumberGap(ga, gb))
            }
            while (i < n && j < m) {
                when {
                    draft[i] == refined[j] -> {
                        flushGap(i, j)
                        out.append(refined[j])
                        i++
                        j++
                        gapA = i
                        gapB = j
                    }
                    lcs[i + 1][j] >= lcs[i][j + 1] -> i++
                    else -> j++
                }
            }
            flushGap(n, m)
            return out.toString()
        }

        private fun convertNumberGap(ga: String, gb: String): String {
            if (ga.isEmpty() || gb.isEmpty()) return gb
            if (CN_NUMBER_WHOLE.matches(gb) && DIGITS_WHOLE.matches(ga)) return ga
            val cnTail = CN_RUN_TAIL.find(gb)
            val digitTail = DIGIT_RUN_TAIL.find(ga)
            if (cnTail != null && digitTail != null && cnTail.value.length < gb.length) {
                return gb.substring(0, cnTail.range.first) + digitTail.value
            }
            val cnHead = CN_RUN_HEAD.find(gb)
            val digitHead = DIGIT_RUN_HEAD.find(ga)
            if (cnHead != null && digitHead != null && cnHead.value.length < gb.length) {
                return digitHead.value + gb.substring(cnHead.range.last + 1)
            }
            return gb
        }

        /**
         * 一整窗（相邻几段合在一起送千问）的结果比各段初稿合起来少了三成以上的字：千问跳过了一截（12-20 一段 120 s 视频上，
         * 提示词带热词时整段漏掉 18 s）。这时按段切回去，漏掉那截落到哪几段说不准，短段逐段查不出来，所以整窗都留初稿。
         */
        internal fun windowLost(drafts: List<String>, refined: String): Boolean {
            val before = drafts.sumOf { contentUnits(it).size }
            return before >= 8 && contentUnits(refined).size * 100 < before * 70
        }

        internal fun isSeverelyTruncated(stage2: String, stage3: String): Boolean {
            val u2 = contentUnits(stage2)
            if (u2.size < 8) return false
            val u3 = contentUnits(stage3)
            return u3.size * 100 < u2.size * 45
        }

        internal fun hasRepetitionHallucination(candidate: String, baseline: String = ""): Boolean {
            val stripped = PUNCT_OR_SPACE.replace(candidate, "")
            if (stripped.length < 5) return false
            val baseStripped = PUNCT_OR_SPACE.replace(baseline, "")

            // 1) 连续 5 个及以上相同字符（如“啊啊啊啊啊”）且原初稿没有该重复
            var runLen = 1
            for (i in 1 until stripped.length) {
                if (stripped[i] == stripped[i - 1]) {
                    runLen++
                    if (runLen >= 5) {
                        val token = stripped.substring(i - 4, i + 1)
                        if (token !in baseStripped) return true
                    }
                } else {
                    runLen = 1
                }
            }

            // 2) 按词/字单元检查连续 3 次及以上重复短语（n = 2..12），或单词连续 4 次重复
            val units = contentUnits(candidate)
            val baseUnits = contentUnits(baseline)
            if (units.size >= 4) {
                var sameUnitRun = 1
                for (i in 1 until units.size) {
                    if (units[i] == units[i - 1]) {
                        sameUnitRun++
                        if (sameUnitRun >= 4 && countConsecutive(baseUnits, units[i]) < 4) return true
                    } else {
                        sameUnitRun = 1
                    }
                }
            }
            val maxGram = minOf(12, units.size / 3)
            for (n in 2..maxGram) {
                var i = 0
                while (i + n * 3 <= units.size) {
                    val g0 = units.subList(i, i + n)
                    val g1 = units.subList(i + n, i + n * 2)
                    val g2 = units.subList(i + n * 2, i + n * 3)
                    if (g0 == g1 && g1 == g2 && !containsTriplet(baseUnits, g0)) {
                        return true
                    }
                    i++
                }
            }
            return false
        }

        private fun countConsecutive(units: List<String>, target: String): Int {
            var best = 0
            var cur = 0
            for (u in units) {
                if (u == target) {
                    cur++
                    if (cur > best) best = cur
                } else {
                    cur = 0
                }
            }
            return best
        }

        private fun containsTriplet(units: List<String>, gram: List<String>): Boolean {
            val n = gram.size
            if (units.size < n * 3) return false
            for (i in 0..(units.size - n * 3)) {
                if (units.subList(i, i + n) == gram &&
                    units.subList(i + n, i + n * 2) == gram &&
                    units.subList(i + n * 2, i + n * 3) == gram
                ) return true
            }
            return false
        }
    }
}
