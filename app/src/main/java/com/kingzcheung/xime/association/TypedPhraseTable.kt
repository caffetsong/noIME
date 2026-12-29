package com.kingzcheung.xime.association

/**
 * 打字学到的词组接续：一个词上屏后，紧接着又上屏了哪个词（「明天」→「开会」），各记几次。
 * 联想时按上文结尾去找学过的词（先找最长的），给出它后面接过的整词，而不是只给下一个字。
 *
 * 只记两段都是汉字、后一段至少两个字的接续：后一段只有一个字时，字和字的接续已经由 [UserNgramCache] 的二元、三元组记了，
 * 再记一遍等于同一个字加两次分。调用方负责加锁（[UserNgramCache] 的 stateLock）。
 */
class TypedPhraseTable {
    data class Prediction(
        val words: List<Pair<String, Float>>,
        val observations: Long,
        val shorterInitialCounts: Map<String, Long> = emptyMap(),
    ) {
        companion object { val EMPTY = Prediction(emptyList(), 0L) }
    }

    private val rows = HashMap<String, HashMap<String, Int>>()
    var size = 0
        private set

    fun record(previous: String, text: String, count: Int = 1) {
        require(count > 0)
        val group = rows.getOrPut(previous) { HashMap() }
        val before = group[text]
        if (before == null) size++
        group[text] = if (before == null) count else Math.addExact(before, count)
    }

    /**
     * 上文结尾最长的、学过的词后面接过的词，按次数占比排；[Prediction.observations] 是那个词后面一共接过几次，
     * 融合时按它慢慢加权（和打字学到的字一样，见 NgramFusionEngine.USER_CONFIDENCE_EVENTS），打过一次不会直接排第一。
     */
    fun predict(context: String, topK: Int = 10): Prediction {
        if (topK <= 0 || rows.isEmpty()) return Prediction.EMPTY
        var single: Prediction? = null
        for (length in minOf(context.length, MAX_LENGTH) downTo 1) {
            val group = rows[context.takeLast(length)] ?: continue
            val total = group.values.sumOf { it.toLong() }
            if (total == 0L) continue
            val words = group.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(topK).map { it.key to (it.value / total.toFloat()) }
            // 一次偶然的长搭配不挤掉反复用过的短搭配。只取一组，长短记录不重复计分。
            if (total >= 2L) return Prediction(words, total, shorterInitialCounts(context, length, group))
            if (single == null) single = Prediction(words, total)
        }
        return single ?: Prediction.EMPTY
    }

    // 词组按「学校明天」预测，字却只按「明天」统计。找到同时记录的短词组，
    // 标出其中已归入整词的首字，避免其他场景的「开会」以单字「开」抢占「放假」。
    private fun shorterInitialCounts(context: String, length: Int, longer: Map<String, Int>): Map<String, Long> {
        for (n in length - 2 downTo 2) {
            val shorter = rows[context.takeLast(n)] ?: continue
            if (longer.keys.none { it in shorter }) continue
            val counts = HashMap<String, Long>()
            for ((word, count) in shorter) {
                val first = word.substring(0, word.offsetByCodePoints(0, 1))
                counts[first] = (counts[first] ?: 0L) + count
            }
            return counts
        }
        return emptyMap()
    }

    fun entries(): List<PersonalContinuation> =
        rows.flatMap { (previous, group) -> group.map { (text, count) -> PersonalContinuation(previous, text, count) } }

    fun replaceWith(entries: List<PersonalContinuation>) {
        rows.clear()
        size = 0
        entries.forEach { record(it.context, it.text, it.count) }
    }

    /** 忘掉指定上文对应的单条词组接续（涵盖上文所有匹配长度的后缀）。 */
    fun remove(context: String, text: String): Boolean {
        if (context.isEmpty() || text.isEmpty() || rows.isEmpty()) return false
        var removed = false
        for (length in minOf(context.length, MAX_LENGTH) downTo 1) {
            val key = context.takeLast(length)
            val group = rows[key] ?: continue
            if (group.remove(text) != null) {
                size--
                removed = true
                if (group.isEmpty()) rows.remove(key)
            }
        }
        return removed
    }

    /** 忘掉某个词作为后续词出现过的所有词组接续（组词忘掉某自造词时同步清理）。 */
    fun removeWord(text: String): Boolean {
        if (text.isEmpty() || rows.isEmpty()) return false
        var removed = false
        val iter = rows.entries.iterator()
        while (iter.hasNext()) {
            val (_, group) = iter.next()
            if (group.remove(text) != null) {
                size--
                removed = true
                if (group.isEmpty()) iter.remove()
            }
        }
        return removed
    }

    companion object {
        /** 复用已有学习文件的上文长度上限。 */
        const val MAX_LENGTH = 8

        /**
         * 一次上屏也可能包含多个词。复用导入语料的切词规则，保留前一个词及前两个词的接续。
         * 单字边界没有明确的选词动作，避免把「联想」错误拆成「联」和另一个词。
         * 上屏运行在主线程，长文本保留原先的字级学习，不在此处切整篇文章。
         */
        internal fun withinCommit(
            text: String,
            isWord: (String) -> Boolean,
            inDictionary: (String) -> Boolean = { false },
        ): List<Pair<String, String>> {
            if (text.length !in 4..96) return emptyList()
            val pairs = mutableListOf<Pair<String, String>>()
            for (run in PersonalLearningData.hanRuns(text)) {
                forEachPair(run, isWord, inDictionary) { left, right -> pairs += left to right }
            }
            return pairs
        }

        /** 每段连续汉字单独处理。文件导入在后台执行，不套用主线程上屏的 96 字上限。 */
        internal fun forEachPair(
            run: String,
            isWord: (String) -> Boolean,
            inDictionary: (String) -> Boolean,
            record: (String, String) -> Unit,
        ) {
            if (run.length < 4) return
            val words = PersonalLearningData.segmentWords(run, WordContinuationTable.MAX_CONTEXT_LENGTH, isWord)
            // 整词已收录时，分词器不会再拆它。仅当两半各自是打字词库里的词时，
            // 才同时学习词内接续，外面的词仍然和完整词相连。单凭聊天相邻两字不拆词。
            for (word in words) {
                if (word.length != 4) continue
                val left = word.take(2)
                val right = word.drop(2)
                if (inDictionary(left) && inDictionary(right)) record(left, right)
            }
            for (i in 1 until words.size) {
                val left = words[i - 1]
                val right = words[i]
                if (!isHanWord(left, 2) || !isHanWord(right, 2)) continue
                record(left, right)
                if (i >= 2) {
                    val context = wordContext(words[i - 2], left)
                    if (context.isNotEmpty()) record(context, right)
                }
            }
        }

        /** 两个完整词都要可信，不能跨标点或切词器未识别的单字。 */
        internal fun wordContext(first: String, second: String): String =
            if (first.length + second.length <= MAX_LENGTH && isHanWord(first, 2) && isHanWord(second, 2))
                first + second else ""

        fun learns(previous: String, text: String): Boolean =
            isHanWord(previous, 1) && isHanWord(text, 2)

        private fun isHanWord(text: String, minLength: Int): Boolean {
            val length = text.codePointCount(0, text.length)
            return length in minLength..MAX_LENGTH &&
                text.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        }
    }
}
