package com.kingzcheung.xime.glide

/**
 * 滑行候选按前文和用户习惯重排（九键、中文 26 键共用）。
 *
 * 每个候选编码的分 = 它对应的词里和前文最搭的那个：ln P(词 | 前文) − ln P(词)（[GlideContextScorer]；
 * 减掉词本身的分是因为识别的代价里已经有词频先验，不重复算），
 * 这个编码有用户上次在同一条线上点过的词时再加 [HABIT]。比分最高的候选差多少，代价就加 [WEIGHT] × 差距（最多 [MAX_GAP]）。
 * 只是一项权重：形状差得远的词，前文再合适也顶不上来；九键同一条线上的词形状完全一样，就看前文和习惯。
 * 权重用两份日常句子的模拟划线（九键、26 键各 1386 笔）选定，见 glide-rank-1120。
 */
internal object GlideRanking {
    /** 每 1 nat 的差距抵多少代价（键宽）。 */
    const val WEIGHT = 0.02f
    /** 差距上限（nat），免得一个罕见搭配把形状差很多的词顶上来。 */
    const val MAX_GAP = 10.0
    /** 上次点过的词加多少（nat）：没有前文时足够压过同一条线上词频的差别，前文明显不搭时仍让位。 */
    const val HABIT = 6.0

    fun rerank(
        candidates: List<GlideCandidate>,
        wordsOf: (String) -> List<String>,
        scorer: GlideContextScorer?,
        preferred: String? = null,
        weight: Float = WEIGHT,
        maxGap: Double = MAX_GAP,
        habit: Double = HABIT,
        /** 与最佳几何候选不同形状（异线）的词，上下文/习惯最多能反超多少 nat（九键大键收窄，防跨路径反杀）。 */
        diffShapeMaxGap: Double = maxGap,
    ): List<GlideCandidate> {
        if (candidates.size < 2) return candidates
        val context = scorer?.takeIf { it.usable }
        if (context == null && preferred == null) return candidates
        val scores = candidates.map { candidate ->
            if (!candidate.listed) return@map Double.NaN
            val words = wordsOf(candidate.word)
            val fit = if (context == null || words.isEmpty()) 0.0 else words.maxOf { context.score(it) - context.alone(it) }
            fit + if (preferred != null && preferred in words) habit else 0.0
        }
        val best = scores.filter { !it.isNaN() }.maxOrNull() ?: return candidates
        if (scores.all { it.isNaN() || it == best }) return candidates
        val primaryShape = GlideDecoder.collapseRepeats(candidates.first().word)
        val sameBest = if (diffShapeMaxGap < maxGap) {
            candidates.indices.filter { !scores[it].isNaN() && GlideDecoder.collapseRepeats(candidates[it].word) == primaryShape }
                .maxOfOrNull { scores[it] }
        } else null
        val cap = if (sameBest != null) minOf(best, sameBest + diffShapeMaxGap) else best
        val ranked = candidates.mapIndexed { index, candidate ->
            val raw = scores[index]
            val same = GlideDecoder.collapseRepeats(candidate.word) == primaryShape
            val score = if (!raw.isNaN() && !same && raw > cap) cap else raw
            val nanGap = if (same) 0.0 else diffShapeMaxGap.coerceAtMost(maxGap)
            val gap = if (score.isNaN()) nanGap else (cap - score).coerceIn(0.0, maxGap)
            candidate.copy(cost = candidate.cost + (weight * gap).toFloat())
        }
        return ranked.sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word })
    }
}
