package com.kingzcheung.xime.glide

import com.kingzcheung.xime.speech.WordLanguageModel

/**
 * 按前文给滑行候选词打分：ln P(词 | 前文)，用词组模型（rime/t9_ngram.lm）。
 *
 * 词组模型的词表里有很多短语（很高兴、注意安全、吃早餐 都是一个词），所以不能只拿前文最后一个词去查「下一个词」：
 * 「我很」+「高兴」在模型里是 我 / 很高兴，按 很 → 高兴 查反而比 很 → 高中 低（11-20 试过，九键上没有改善）。
 * 这里把前文末尾一段和候选词连成一串，按模型的词表求最可能的切分（三元，Viterbi），
 * 候选词的分 = 连起来整串的分 − 前文自己的分；跨过前文和候选词边界的词（很|高兴 → 很高兴）照样算进去。
 *
 * 前文只取末尾连着的汉字（最多 [TAIL] 个）；末尾是标点、字母、空格时当句首，不打分。一个前文建一次，候选词共用前文那段的格子。
 */
internal class GlideContextScorer(private val lm: WordLanguageModel, left: String?) {
    /** 用到的前文；空时没有前文可用。 */
    val tail: String = tailOf(left)
    private val base: List<HashMap<Long, Double>> = if (tail.isEmpty()) emptyList() else lattice(tail, null)
    private val baseBest: Double = base.lastOrNull()?.values?.maxOrNull() ?: 0.0
    private val cache = HashMap<String, Double>()

    val usable: Boolean get() = tail.isNotEmpty() && base.last().isNotEmpty()

    /** ln P([word] | 前文)；没有前文时为 0。 */
    fun score(word: String): Double {
        if (!usable || word.isEmpty()) return 0.0
        return cache.getOrPut(word) {
            val all = lattice(tail + word, base)
            (all.last().values.maxOrNull() ?: return@getOrPut UNREACHABLE) - baseBest
        }
    }

    private val aloneCache = HashMap<String, Double>()

    /** 没有前文时 [word] 自己的分（句首、按模型切分）。 */
    fun alone(word: String): Double = aloneCache.getOrPut(word) {
        lattice(word, null).last().values.maxOrNull() ?: UNREACHABLE
    }

    /** 完整独立短语的句子得分（句首有 <s> 时用 <s> 起头并在末尾补 </s>，无前文时区分句首主语与句末语气词）。 */
    fun utterance(word: String): Double {
        if (usable) return score(word)
        val bos = lm.bosId
        val eos = lm.eosId
        if (bos < 0) return alone(word)
        val n = word.length
        if (n == 0) return 0.0
        val table = Array(n + 1) { HashMap<Long, Double>() }
        table[0][pack(START, bos)] = 0.0
        for (i in 0 until n) {
            val states = table[i]
            if (states.isEmpty()) continue
            prune(states)
            for (end in i + 1..minOf(n, i + MAX_WORD)) {
                val piece = word.substring(i, end)
                val id = lm.id(piece)
                if (id < 0 && piece.length > 1) continue
                val next = table[end]
                for ((key, sc) in states) {
                    val prev2 = (key ushr 32).toInt(); val prev = key.toInt()
                    val step = when {
                        prev < 0 -> lm.unigram(id)
                        prev2 < 0 -> lm.bigram(prev, id)
                        else -> lm.trigram(prev2, prev, id)
                    }
                    val total = sc + step + (if (id < 0) UNKNOWN_CHAR else 0.0)
                    val k = pack(prev, id)
                    val old = next[k]
                    if (old == null || total > old) next[k] = total
                }
            }
        }
        val finals = table[n]
        if (finals.isEmpty()) return UNREACHABLE
        if (eos < 0) return finals.values.max()
        var best = Double.NEGATIVE_INFINITY
        for ((key, sc) in finals) {
            val prev2 = (key ushr 32).toInt(); val prev = key.toInt()
            val endStep = when {
                prev < 0 -> lm.unigram(eos)
                prev2 < 0 -> lm.bigram(prev, eos)
                else -> lm.trigram(prev2, prev, eos)
            }
            val total = sc + endStep
            if (total > best) best = total
        }
        return best
    }

    /**
     * 每个位置一张「(前前一个词, 前一个词) → 最好分」的表。给了 [prefix]（同一前文的格子）时，前文那段直接沿用，
     * 只补以前文之后为终点的词。
     */
    private fun lattice(text: String, prefix: List<HashMap<Long, Double>>?): List<HashMap<Long, Double>> {
        val n = text.length
        val table = ArrayList<HashMap<Long, Double>>(n + 1)
        val reused = prefix?.size ?: 0
        for (i in 0..n) table += if (i < reused) prefix!![i] else HashMap()
        if (reused == 0) table[0][pack(START, START)] = 0.0
        val firstEnd = if (reused == 0) 1 else reused
        for (i in 0 until n) {
            val states = table[i]
            if (states.isEmpty()) continue
            prune(states)
            val minEnd = maxOf(i + 1, firstEnd)
            for (end in minEnd..minOf(n, i + MAX_WORD)) {
                val piece = text.substring(i, end)
                val id = lm.id(piece)
                if (id < 0 && piece.length > 1) continue
                val next = table[end]
                for ((key, score) in states) {
                    val prev2 = (key ushr 32).toInt(); val prev = key.toInt()
                    val step = when {
                        prev == START -> lm.unigram(id)
                        prev2 == START -> lm.bigram(prev, id)
                        else -> lm.trigram(prev2, prev, id)
                    }
                    val total = score + step + (if (id < 0) UNKNOWN_CHAR else 0.0)
                    val k = pack(prev, id)
                    val old = next[k]
                    if (old == null || total > old) next[k] = total
                }
            }
        }
        return table
    }

    private fun prune(states: HashMap<Long, Double>) {
        if (states.size <= BEAM) return
        val keep = states.entries.sortedByDescending { it.value }.take(BEAM).map { it.key }.toHashSet()
        states.keys.retainAll(keep)
    }

    companion object {
        /** 前文最多取几个字。 */
        const val TAIL = 6
        /** 词组模型里最长看几个字的词。 */
        const val MAX_WORD = 6
        private const val BEAM = 12
        private const val START = -2
        /** 模型没见过的单字另扣一点，免得拆成生字比认得的词还合算。 */
        private const val UNKNOWN_CHAR = -2.0
        private const val UNREACHABLE = -40.0

        private fun pack(prev2: Int, prev: Int): Long = (prev2.toLong() shl 32) or (prev.toLong() and 0xffffffffL)

        fun tailOf(left: String?): String {
            if (left.isNullOrEmpty()) return ""
            var start = left.length
            while (start > 0 && left.length - start < TAIL && isHan(left[start - 1])) start--
            return left.substring(start)
        }

        private fun isHan(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿'
    }
}
