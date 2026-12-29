package com.kingzcheung.xime.glide

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 按按键物理尺寸与网格密度分层的滑行评分配置（2026-12-09 顶层原则）：
 * - 九键（3×3 大键）已用大按键换取高物理容错，位置容错与异线词频/上下文权重必须低，忠实于真实轨迹与拐点；
 * - 14 键 / 合并键（4~5 列中键）居中；
 * - 26 键（10 列小键）按键小而密，需要较高几何对齐容错与先验辅助。
 */
data class GlideScoringProfile(
    val priorWeight: Float,
    val band: Int,
    val maxEndpoint: Float,
    val turnPenalty: Float = 0f,
    val diffShapeMaxGap: Double = GlideRanking.MAX_GAP,
    val repeatStepCost: Float = SyllableGlide.KEY_COST + SyllableGlide.REPEAT_COST,
) {
    companion object {
        /** 26 键（小键高容错）：沿用既有基线参数。 */
        val QWERTY = GlideScoringProfile(
            priorWeight = 0.20f,
            band = GlideDecoder.SAMPLES / 4,
            maxEndpoint = 1.0f,
            turnPenalty = 0f,
            diffShapeMaxGap = GlideRanking.MAX_GAP,
            repeatStepCost = SyllableGlide.KEY_COST + SyllableGlide.REPEAT_COST,
        )

        /** 14 键 / 合并键（中键中容错）：供后续合并键滑行复用。 */
        val MERGED = GlideScoringProfile(
            priorWeight = 0.10f,
            band = 6,
            maxEndpoint = 0.85f,
            turnPenalty = 0.02f,
            diffShapeMaxGap = 4.0,
            repeatStepCost = 0.35f,
        )

        /** 九键（大键低位置容错 + 拐点核验 + 异线上下文上限收窄 + 同键连按仅按词频竞争）。 */
        val T9 = GlideScoringProfile(
            priorWeight = 0.05f,
            band = 5,
            maxEndpoint = 0.75f,
            turnPenalty = 0.05f,
            diffShapeMaxGap = 2.0,
            repeatStepCost = 0.05f,
        )
    }
}

/**
 * 英文滑行识别：把手指轨迹与词表中每个词“经过各字母键中心”的折线比较。
 *
 * 坐标统一除以键宽 [GlideKeyboard.keyUnit]，轨迹与模板都按弧长重采样到 [SAMPLES] 点，
 * 先用起点、终点距离筛掉绝大多数词，再对剩余词做带约束的 DTW；
 * 形状代价加上起止点偏差和词频先验（按 english.txt 的频率排名）排序。
 * 相邻重复字母合并（hello 与 helo 轨迹相同），同一轨迹的词按词频区分。
 * 源自 tools/glide_lab 的离线基线，只返回候选，不提交文字。
 */
class GlideKeyboard(
    val keyUnit: Float,
    val centers: Map<Char, Pair<Float, Float>>,
    /** 可选的键矩形（原始坐标：[left, top, right, bottom]），大键布局用于显著拐点核验。 */
    val rects: Map<Char, FloatArray> = emptyMap(),
    /** 纵向键高单位（竖屏手机高宽比常为 1.3~1.6）；缺省等于 [keyUnit] 保持既有几何兼容。 */
    val keyHeight: Float = keyUnit,
) {
    init {
        require(keyUnit.isFinite() && keyUnit > 0f)
        require(keyHeight.isFinite() && keyHeight > 0f)
    }

    /** 同一布局（键位置按 1/8 键宽量化，附带高宽比）复用模板。 */
    val revision: Int = 31 * centers.entries.sortedBy { it.key }.fold(17) { hash, (key, point) ->
        31 * (31 * (31 * hash + key.code) + (point.first / keyUnit * 8f).toInt()) + (point.second / keyUnit * 8f).toInt()
    } + (keyHeight / keyUnit * 8f).toInt()
}

/**
 * [cost] 含词频先验，用来排序；[shape] 只算轨迹（形状与起止点），按上下文重排时与双词表相加。
 * [listed]：编码在滑行词表里（雾凇常用词）；按音节拼出来的词表外编码为假。
 * [confidence]：校准后的识别置信度 [0, 1]；低置信度时保留可编辑编码与多候选，避免强制提交错误词。
 */
data class GlideCandidate(
    val word: String,
    val cost: Float,
    val shape: Float = cost,
    val listed: Boolean = true,
    val confidence: Float = 1f,
) {
    val isLowConfidence: Boolean get() = confidence < LOW_CONFIDENCE_THRESHOLD

    companion object {
        const val LOW_CONFIDENCE_THRESHOLD = 0.42f
    }
}

/**
 * 中文滑行首选之后给的备选编码：只要词表里的（11-16：「你吗斯里克」「你吗思路个」这种按音节拼出来、
 * 词库里没有的串，Rime 只能逐字凑句，不能当备选）。首选照旧交给 Rime，和点按打字一样。
 */
fun chineseGlideAlternatives(candidates: List<GlideCandidate>): List<String> =
    candidates.drop(1).filter { it.listed }.map { it.word }

/**
 * [maxEndpoint]：起点、终点离词的首末键中心最远多少（单位：键宽）；九键的键大、键少，收紧到不含上下相邻键，
 * 否则每次要比对的词多好几倍。
 */
class GlideDecoder(
    private val keyboard: GlideKeyboard,
    words: List<String>,
    private val maxEndpoint: Float = MAX_ENDPOINT,
    /** 中文：另按音节逐键认一遍（[SyllableGlide]），词表里没有的连划（如「印度一」）也能出整串编码。 */
    syllables: List<String>? = null,
    /** 轨迹至少多长（键宽）才认；九键另给（[T9Glide.MIN_PATH]）。 */
    private val minPath: Float = MIN_PATH_KEYS,
    /** 仅 26 键全拼提供，短词和主词表命中无需打开扩展表。 */
    private val phrases: (() -> GlidePhrases?)? = null,
    /** 按布局物理尺寸分层的评分参数，默认 26 键配置。 */
    private val profile: GlideScoringProfile = GlideScoringProfile.QWERTY,
) {
    private val syllableGlide = syllables?.let { SyllableGlide(keyboard, it, words, profile.repeatStepCost) }
    /** [shape] 是合并相邻重复字母后的写法，形状相同的词只比一次。 */
    private class Template(val word: String, val shape: String, val prior: Float, val xs: FloatArray, val ys: FloatArray)

    /** 起止点够近的词：[endpoints] 是起止点偏差的代价，[turnCost] 是缺失显著拐点的惩罚，[least] 是代价下界。 */
    private class Reachable(val template: Template, val endpoints: Float, val turnCost: Float, val least: Float)

    private val templates: List<Template>
    /** 各词首末键中心另存成连续数组：每一笔都要扫一遍全部词，绝大多数词在这一步就筛掉，不必去碰各词的模板。 */
    private val known: Set<String>
    private val startX: FloatArray
    private val startY: FloatArray
    private val endX: FloatArray
    private val endY: FloatArray
    val revision: Int get() = keyboard.revision

    init {
        val count = words.size.coerceAtLeast(1)
        val logMax = ln(count + 1.0).toFloat()
        templates = words.withIndex().mapNotNull { (rank, word) ->
            if (word.length !in 1..MAX_WORD || !word.all { keyboard.centers.containsKey(it) }) return@mapNotNull null
            val code = collapseRepeats(word)
            val px = FloatArray(code.length) { keyboard.centers.getValue(code[it]).first / keyboard.keyUnit }
            val py = FloatArray(code.length) { keyboard.centers.getValue(code[it]).second / keyboard.keyUnit }
            val (xs, ys) = resample(px, py)
            Template(word, code, ln(rank + 2.0).toFloat() / logMax, xs, ys)
        }
        known = templates.mapTo(HashSet()) { it.word }
        startX = FloatArray(templates.size) { templates[it].xs[0] }
        startY = FloatArray(templates.size) { templates[it].ys[0] }
        endX = FloatArray(templates.size) { templates[it].xs[SAMPLES - 1] }
        endY = FloatArray(templates.size) { templates[it].ys[SAMPLES - 1] }
    }

    // Filter by both endpoints before visiting individual templates. Resampling can
    // move the last point slightly, so cover the actual bounds for each key.
    private class KeyGroup(size: Int) {
        val members = java.util.BitSet(size)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        fun add(i: Int, x: Float, y: Float) {
            members.set(i)
            minX = min(minX, x)
            minY = min(minY, y)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
        }

        fun near(x: Float, y: Float, bound: Float): Boolean {
            val dx = x - x.coerceIn(minX, maxX)
            val dy = y - y.coerceIn(minY, maxY)
            return dx * dx + dy * dy <= bound
        }
    }

    private fun groupKeys(first: Boolean): Collection<KeyGroup> {
        val groups = HashMap<Char, KeyGroup>()
        for (i in templates.indices) {
            val word = templates[i].word
            val key = if (first) word.first() else word.last()
            val group = groups.getOrPut(key) { KeyGroup(templates.size) }
            if (first) group.add(i, startX[i], startY[i]) else group.add(i, endX[i], endY[i])
        }
        return groups.values
    }

    private val starts = if (syllableGlide != null) groupKeys(true) else null
    private val ends = if (syllableGlide != null) groupKeys(false) else null

    private fun matching(groups: Collection<KeyGroup>, x: Float, y: Float, bound: Float): java.util.BitSet {
        val bits = java.util.BitSet(templates.size)
        for (group in groups) if (group.near(x, y, bound)) bits.or(group.members)
        return bits
    }

    val size: Int get() = templates.size

    /** 合并相邻重复字母后的写法 → 这样写的词（按词频）；九键同一条线的词形状完全一样。 */
    private val byShape: Map<String, List<Template>> by lazy { templates.groupBy { it.shape } }

    /**
     * 和 [candidate] 形状完全一样（只差连按同一个键）的词表词，按同一笔的形状代价加各自的词频先验算代价；不含它自己。
     * 九键滑行按前文、习惯重排时，这些词识别本身分不出来，都要拿来比（#214）。
     */
    fun sameShape(candidate: GlideCandidate): List<GlideCandidate> =
        byShape[collapseRepeats(candidate.word)].orEmpty().filter { it.word != candidate.word }
            .map { GlideCandidate(it.word, candidate.shape + it.prior * profile.priorWeight, candidate.shape) }

    /** 提取轨迹里明确拐弯（夹角 >= 50°）且落在某键核心区（四边各缩进 15%）的键，供大键布局防折返被吞。 */
    private fun extractTurnKeys(qx: FloatArray, qy: FloatArray): CharArray {
        if (profile.turnPenalty <= 0f || keyboard.rects.isEmpty() || qx.size < 3) return CharArray(0)
        val unit = keyboard.keyUnit
        val outX = ArrayList<Float>(qx.size)
        val outY = ArrayList<Float>(qy.size)
        outX += qx[0]; outY += qy[0]
        var carry = 0f
        val step = 0.25f
        for (i in 1 until qx.size) {
            var x0 = qx[i - 1]; var y0 = qy[i - 1]
            var length = hypot(qx[i] - x0, qy[i] - y0)
            while (carry + length >= step && length > 0f) {
                val f = (step - carry) / length
                x0 += (qx[i] - x0) * f; y0 += (qy[i] - y0) * f
                outX += x0; outY += y0
                length = hypot(qx[i] - x0, qy[i] - y0)
                carry = 0f
            }
            carry += length
        }
        if (outX.last() != qx.last() || outY.last() != qy.last()) { outX += qx.last(); outY += qy.last() }
        val span = 2
        if (outX.size <= span * 2) return CharArray(0)
        val turns = StringBuilder()
        for (i in span until outX.size - span) {
            val a = atan2((outY[i] - outY[i - span]).toDouble(), (outX[i] - outX[i - span]).toDouble())
            val b = atan2((outY[i + span] - outY[i]).toDouble(), (outX[i + span] - outX[i]).toDouble())
            var deg = Math.toDegrees(abs(b - a))
            if (deg > 180.0) deg = 360.0 - deg
            if (deg >= TURN_DEGREES) {
                val px = outX[i] * unit
                val py = outY[i] * unit
                for ((key, rect) in keyboard.rects) {
                    val dx = (rect[2] - rect[0]) * TURN_CORE_INSET
                    val dy = (rect[3] - rect[1]) * TURN_CORE_INSET
                    if (px >= rect[0] + dx && px <= rect[2] - dx && py >= rect[1] + dy && py <= rect[3] - dy) {
                        if (turns.indexOf(key) < 0) turns.append(key)
                        break
                    }
                }
            }
        }
        return turns.toString().toCharArray()
    }

    /** [xs]/[ys] 为与键中心同一坐标系的轨迹点；轨迹过短或没有足够接近的词时返回空表。 */
    fun decode(xs: FloatArray, ys: FloatArray, limit: Int = 6, ts: LongArray? = null): List<GlideCandidate> =
        decodeInternal(xs, ys, limit, ts, endpointCap = maxEndpoint, shapeCap = MAX_SHAPE, bandWidth = profile.band, relaxed = false)

    /**
     * 兜底识别（2026-12-25）：严格匹配与去首尾甩笔均无候选时，放宽起止点与形状门槛，
     * 按大概位置与大概形状挑最可信的候选，避免单音节或松弛滑行整串被丢弃。
     */
    fun decodeRelaxed(xs: FloatArray, ys: FloatArray, limit: Int = 6, ts: LongArray? = null): List<GlideCandidate> {
        val yRatio = max(1f, keyboard.keyHeight / keyboard.keyUnit)
        val wide = decodeInternal(
            xs, ys, limit, ts,
            endpointCap = max(maxEndpoint * RELAXED_ENDPOINT_FACTOR, RELAXED_ENDPOINT_MIN * yRatio),
            shapeCap = RELAXED_SHAPE * max(1f, yRatio * 0.85f),
            bandWidth = SAMPLES / 2,
            relaxed = true,
        )
        if (wide.isNotEmpty()) return wide
        return decodeInternal(
            xs, ys, limit, ts,
            endpointCap = FALLBACK_ENDPOINT_MAX * yRatio,
            shapeCap = FALLBACK_SHAPE_MAX * yRatio,
            bandWidth = SAMPLES / 2,
            relaxed = true,
        )
    }

    private fun decodeInternal(
        xs: FloatArray, ys: FloatArray, limit: Int, ts: LongArray?,
        endpointCap: Float, shapeCap: Float, bandWidth: Int, relaxed: Boolean,
    ): List<GlideCandidate> {
        if (limit <= 0 || xs.size < 2 || xs.size != ys.size) return emptyList()
        val unit = keyboard.keyUnit
        val qx = FloatArray(xs.size) { xs[it] / unit }
        val qy = FloatArray(ys.size) { ys[it] / unit }
        if (pathLength(qx, qy) < minPath) return emptyList()
        val band = bandWidth
        val priorWeight = profile.priorWeight
        val turnPenalty = profile.turnPenalty
        val turnKeys = extractTurnKeys(qx, qy)
        val (sx, sy) = resample(qx, qy)
        val envelope = Envelope(sx, sy, band)
        val last = SAMPLES - 1
        // 先比平方（略放宽）筛掉远的词，留下的再照原样开方比较，结果与直接开方一样。
        val near = endpointCap * endpointCap * 1.001f
        val reachable = ArrayList<Reachable>()
        val matches = if (starts == null || ends == null) null else
            matching(starts, sx[0], sy[0], near).apply { and(matching(ends, sx[last], sy[last], near)) }
        // Iterate in original dictionary order so equal costs stay stable.
        var next = matches?.nextSetBit(0) ?: 0
        while (next >= 0 && next < templates.size) {
            val index = next
            next = matches?.nextSetBit(index + 1) ?: (index + 1)
            val ax = sx[0] - startX[index]; val ay = sy[0] - startY[index]
            if (ax * ax + ay * ay > near) continue
            val bx = sx[last] - endX[index]; val by = sy[last] - endY[index]
            if (bx * bx + by * by > near) continue
            val template = templates[index]
            val start = hypot(sx[0] - template.xs[0], sy[0] - template.ys[0])
            if (start > endpointCap) continue
            val end = hypot(sx[last] - template.xs[last], sy[last] - template.ys[last])
            if (end > endpointCap) continue
            // 下界（几十次加法）已超过形状上限的词，DTW 算完只会更大。
            val lower = envelope.lowerBound(template.xs, template.ys, start, end)
            if (lower > shapeCap + BOUND_SLACK) continue
            val endpoints = (start + end) / 2f * ENDPOINT_WEIGHT
            var turnCost = 0f
            if (turnKeys.isNotEmpty()) {
                for (tk in turnKeys) if (template.shape.indexOf(tk) < 0) turnCost += turnPenalty
            }
            reachable += Reachable(template, endpoints, turnCost, endpoints + turnCost + template.prior * priorWeight + lower)
        }
        // 按“代价至少多少”从小到大算 DTW：前几名很快凑齐，后面的词下界一超过第 limit 名就全部不用算。
        // 形状相同的词起止点一样、只差词频，仍按词频先后算到，与逐个算的结果一样。
        reachable.sortBy { it.least }
        val results = ArrayList<GlideCandidate>()
        val shapes = HashMap<String, Float>()
        // 已有 limit 个候选后，第 limit 好的代价；比它差的词不必算完。
        val kept = java.util.PriorityQueue<Float>(limit.coerceAtLeast(1), reverseOrder())
        for (item in reachable) {
            if (kept.size >= limit && item.least > kept.peek() + BOUND_SLACK) break
            val template = item.template
            val fixed = item.endpoints + item.turnCost + template.prior * priorWeight
            val bound = if (kept.size < limit) shapeCap else min(shapeCap, kept.peek() - fixed)
            val shape = shapes.getOrPut(template.shape) { dtw(sx, sy, template.xs, template.ys, bound, band) }
            if (shape > shapeCap) continue
            val geometry = shape + item.endpoints + item.turnCost
            val cost = geometry + template.prior * priorWeight
            results += GlideCandidate(template.word, cost, geometry)
            if (kept.size < limit) kept += cost else if (cost < kept.peek()) { kept.poll(); kept += cost }
        }
        // 按音节认出的编码不在词表里时，与词表结果用同一把尺子（形状 + 起止点）比，词频按比词表最后一名还差算。
        // 直线路过的键加不加，形状几乎一样，按音节识别自己的名次（[SYLLABLE_RANK_COST]）分先后。
        var longGeometry: Float? = null
        val allowSameShapeUnlisted = profile.repeatStepCost < 0.2f
        val path = syllableGlide?.decodePath(qx, qy, limit = if (allowSameShapeUnlisted) 6 else 3, ts = ts, relaxed = relaxed)
        val codes = path?.codes.orEmpty()
        val unlistedShapeBaseRank = HashMap<String, Int>()
        val unlistedEndpointCap = endpointCap + SyllableGlide.OFFSET_MAX
        codes.forEachIndexed { rank, code ->
            if (code in known || code.length > MAX_SENTENCE_KEYS) return@forEachIndexed
            val shape = collapseRepeats(code)
            // 26 键末尾多按几下同一个键（naer / naerrr）只留名次最前的一串；九键同折线含不同连键音节（如 一堆吗 9438462 / 这对吗 94338462），
            // 在词表内无同形状整词时最多留 3 个交给词组语言模型分通顺度。
            val existingSame = results.count { collapseRepeats(it.word) == shape }
            if (existingSame > 0 && (!allowSameShapeUnlisted || existingSame >= 3 || results.any { it.listed && collapseRepeats(it.word) == shape })) {
                return@forEachIndexed
            }
            val baseRank = unlistedShapeBaseRank.getOrPut(shape) { rank }
            val px = FloatArray(shape.length) { keyboard.centers.getValue(shape[it]).first / unit }
            val py = FloatArray(shape.length) { keyboard.centers.getValue(shape[it]).second / unit }
            val (tx, ty) = resample(px, py)
            val start = hypot(sx[0] - tx[0], sy[0] - ty[0])
            val end = hypot(sx[last] - tx[last], sy[last] - ty[last])
            if (start > unlistedEndpointCap || end > unlistedEndpointCap) return@forEachIndexed
            // 一笔划几个词的长编码：整笔只取 [SAMPLES] 个点，十几个键的形状比不准（对的那串常被判成差得远，或者和认错一个键的
            // 那串分不出先后），所以不按形状筛，也不按形状重排：都用按音节识别第一名的形状代价，先后照它给的名次。
            val long = shape.length > LONG_SHAPE_KEYS
            val dtw = shapes.getOrPut(shape) { dtw(sx, sy, tx, ty, bound = shapeCap, bandWidth = band) }
            if (!long && dtw > shapeCap) return@forEachIndexed
            val own = dtw + (start + end) / 2f * ENDPOINT_WEIGHT
            val geometry = if (long) longGeometry ?: own.coerceAtMost(shapeCap).also { longGeometry = it } else own
            val rankPenalty = baseRank * SYLLABLE_RANK_COST + existingSame * 0.01f
            results += GlideCandidate(code, geometry + UNLISTED_PRIOR * priorWeight + rankPenalty, geometry, listed = false)
        }
        val ordered = results.sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word })
        val first = ordered.firstOrNull()
        // 长笔有时被更常见但少了一段的整词挤掉，甚至目标本身在主表却被起点过滤。
        // 仅全拼提供采样时间。重新比较音节路径，避免词表内外两套先验重复惩罚长句。
        if (first?.listed == true && codes.isNotEmpty() && codes.first() != first.word &&
            codes.first().length > LONG_SHAPE_KEYS && path?.timed == true) {
            val better = compareLongPaths(qx, qy, first, codes)
            if (better != null) return (listOf(better) + ordered.filterNot { it.word == better.word }).take(limit)
        }
        if (phrases == null || first == null || first.listed || first.word.length !in GlidePhrases.LENGTHS) {
            return ordered.take(limit)
        }
        val nearby = phrases()?.matches(first.word).orEmpty()
        if (nearby.isEmpty()) return ordered.take(limit)
        val best = matchPhrase(qx, qy, first.word, nearby) ?: return ordered.take(limit)
        // 与长编码共用几何分，保留原首选和其它备选。短语只有拼音，仍然交给 Rime 选字。
        val promoted = first.copy(word = best, cost = first.cost - SYLLABLE_RANK_COST)
        return (listOf(promoted) + ordered.filterNot { it.word == best }).take(limit)
    }

    /** 相同采样密度下复核整笔。词表内外各自的 32 点代价不能用于判断局部折返。 */
    private inner class FinePath(x: FloatArray, y: FloatArray) {
        private val samples = resampleTo(x, y, PHRASE_SAMPLES)

        fun cost(code: String, endpoints: Boolean = false): Float {
            val (sx, sy) = samples
            val px = FloatArray(code.length)
            val py = FloatArray(code.length)
            for (i in code.indices) {
                val p = keyboard.centers[code[i]] ?: return Float.POSITIVE_INFINITY
                px[i] = p.first / keyboard.keyUnit
                py[i] = p.second / keyboard.keyUnit
            }
            val (tx, ty) = resampleTo(px, py, sx.size)
            val shape = dtw(sx, sy, tx, ty)
            if (!endpoints) return shape
            val start = hypot(sx.first() - tx.first(), sy.first() - ty.first())
            val end = hypot(sx.last() - tx.last(), sy.last() - ty.last())
            // 音节搜索第二遍会修正整笔偏移，原始坐标也给它保留相同的余量。
            if (max(start, end) > maxEndpoint + SyllableGlide.OFFSET_MAX) return Float.POSITIVE_INFINITY
            return shape + (start + end) / 2f * ENDPOINT_WEIGHT
        }
    }

    private fun compareLongPaths(x: FloatArray, y: FloatArray, first: GlideCandidate, codes: List<String>): GlideCandidate? {
        val path = FinePath(x, y)
        // 不足一个音节顺位的几何差保留整词，防止轻微抖动把短词拆成长串。
        var best = min(MAX_SHAPE, path.cost(first.word, endpoints = true)) - SYLLABLE_RANK_COST
        var winner: GlideCandidate? = null
        codes.forEachIndexed { rank, code ->
            if (code == first.word || code.length !in (LONG_SHAPE_KEYS + 1)..MAX_SENTENCE_KEYS) return@forEachIndexed
            val shape = path.cost(code, endpoints = true)
            val score = shape + rank * SYLLABLE_RANK_COST
            if (score < best) {
                best = score
                winner = GlideCandidate(code, first.cost - SYLLABLE_RANK_COST, shape, listed = code in known)
            }
        }
        return winner
    }

    /** 只复核近邻短语，要求与原码的路径接近且绝对偏差不过大。 */
    private fun matchPhrase(x: FloatArray, y: FloatArray, first: String, matches: List<String>): String? {
        val path = FinePath(x, y)
        var bound = min(MAX_PHRASE_SHAPE, path.cost(first) + PHRASE_SLACK)
        var best: String? = null
        for (phrase in matches) {
            if (phrase in known) continue
            val score = path.cost(phrase)
            if (score < bound) { best = phrase; bound = score }
        }
        return best
    }

    companion object {
        private const val PHRASE_SAMPLES = 64
        private const val MAX_PHRASE_SHAPE = 0.60f
        private const val PHRASE_SLACK = 0.10f
        const val SAMPLES = 32
        const val MAX_WORD = 40
        // 连划多个词的中文编码可以比单个词表模板更长。
        const val MAX_SENTENCE_KEYS = 72
        const val MIN_PATH_KEYS = 0.75f
        const val MAX_ENDPOINT = 1.0f
        const val MAX_SHAPE = 1.0f
        private const val RELAXED_ENDPOINT_FACTOR = 2.0f
        private const val RELAXED_ENDPOINT_MIN = 1.8f
        private const val RELAXED_SHAPE = 1.8f
        private const val FALLBACK_ENDPOINT_MAX = 4.0f
        private const val FALLBACK_SHAPE_MAX = 3.5f
        const val ENDPOINT_WEIGHT = 0.35f
        /** 下界与 DTW 求和顺序不同，浮点误差留一点余量，保证筛掉的词 DTW 算完也一定超过 bound。 */
        private const val BOUND_SLACK = 1e-4f
        /** 常用词与罕见词之间最多差这么多形状代价（单位：键宽）。 */
        const val PRIOR_WEIGHT = 0.2f
        /** 词表外、按音节认出的编码的词频先验（词表内 0～1）。 */
        const val UNLISTED_PRIOR = 1.5f
        const val SYLLABLE_RANK_COST = 0.05f
        /** 合并重复字母后超过这么多个键的编码算「长」：按音节识别的结果不再按整笔形状筛和重排。 */
        const val LONG_SHAPE_KEYS = 8

        internal fun collapseRepeats(word: String): String = buildString {
            for (char in word) if (isEmpty() || last() != char) append(char)
        }

        private fun pathLength(xs: FloatArray, ys: FloatArray): Float {
            var length = 0f
            for (i in 1 until xs.size) length += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            return length
        }

        /** 按弧长等距取样；停顿不增加样本。单点（单字母词）重复同一点。 */
        internal fun resample(xs: FloatArray, ys: FloatArray): Pair<FloatArray, FloatArray> = resampleTo(xs, ys, SAMPLES)

        /** 按弧长等距取 [count] 点。 */
        internal fun resampleTo(xs: FloatArray, ys: FloatArray, count: Int): Pair<FloatArray, FloatArray> {
            val outX = FloatArray(count)
            val outY = FloatArray(count)
            val cumulative = FloatArray(xs.size)
            for (i in 1 until xs.size) cumulative[i] = cumulative[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            val total = cumulative.last()
            if (total <= 0f) {
                outX.fill(xs[0]); outY.fill(ys[0])
                return outX to outY
            }
            var segment = 1
            for (sample in 0 until count) {
                val target = total * sample / (count - 1)
                while (segment < xs.lastIndex && cumulative[segment] < target) segment++
                val length = cumulative[segment] - cumulative[segment - 1]
                val fraction = if (length <= 0f) 0f else ((target - cumulative[segment - 1]) / length).coerceIn(0f, 1f)
                outX[sample] = xs[segment - 1] + fraction * (xs[segment] - xs[segment - 1])
                outY[sample] = ys[segment - 1] + fraction * (ys[segment] - ys[segment - 1])
            }
            return outX to outY
        }

        /** 两点距离；比 kotlin.math.hypot（走 Math.hypot，防溢出但慢很多）快，坐标都是几个键宽，不会溢出。 */
        private fun hypot(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

        /** DTW 的默认带宽（26 键）：第 i 个样本只与对方第 i±[BAND] 个样本对齐。 */
        private const val BAND = SAMPLES / 4
        private const val TURN_DEGREES = 50.0
        private const val TURN_CORE_INSET = 0.15f

        /**
         * 轨迹每个样本附近（±[band]）的外接矩形。DTW 路径上模板的每个样本至少对齐一个带宽内的轨迹样本，
         * 所以“模板各样本到对应矩形的距离”之和不超过 DTW 代价，可作下界（LB_Keogh），每个词只算 [SAMPLES] 次距离。
         */
        private class Envelope(xs: FloatArray, ys: FloatArray, band: Int = BAND) {
            private val minX = FloatArray(SAMPLES); private val maxX = FloatArray(SAMPLES)
            private val minY = FloatArray(SAMPLES); private val maxY = FloatArray(SAMPLES)

            init {
                for (j in 0 until SAMPLES) {
                    var x0 = Float.POSITIVE_INFINITY; var x1 = Float.NEGATIVE_INFINITY
                    var y0 = Float.POSITIVE_INFINITY; var y1 = Float.NEGATIVE_INFINITY
                    for (i in max(0, j - band)..min(SAMPLES - 1, j + band)) {
                        x0 = min(x0, xs[i]); x1 = max(x1, xs[i]); y0 = min(y0, ys[i]); y1 = max(y1, ys[i])
                    }
                    minX[j] = x0; maxX[j] = x1; minY[j] = y0; maxY[j] = y1
                }
            }

            /**
             * 与 [dtw] 同一单位（按样本数归一）。DTW 首尾固定，首样本、末样本的那一格必在路径上，
             * 直接用已算好的起点距离 [start]、终点距离 [end]。
             */
            fun lowerBound(bx: FloatArray, by: FloatArray, start: Float, end: Float): Float {
                var sum = start + end
                for (j in 1 until SAMPLES - 1) {
                    val dx = if (bx[j] < minX[j]) minX[j] - bx[j] else if (bx[j] > maxX[j]) bx[j] - maxX[j] else 0f
                    val dy = if (by[j] < minY[j]) minY[j] - by[j] else if (by[j] > maxY[j]) by[j] - maxY[j] else 0f
                    if (dx != 0f || dy != 0f) sum += hypot(dx, dy)
                }
                return sum / SAMPLES
            }
        }

        /**
         * 首尾固定、带宽为四分之一的 DTW，按样本数归一。
         * 一整行都超过 [bound]（不超过 [MAX_SHAPE]）时提前结束、当作筛掉：累计代价逐行只增不减，
         * 最后的结果只会更大，这个词反正进不了前几名，排出的候选与算完一样。
         */
        private fun dtw(ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray, bound: Float = MAX_SHAPE, bandWidth: Int = BAND): Float {
            val n = ax.size
            val band = max(1, bandWidth)
            var previous = FloatArray(n + 1) { Float.POSITIVE_INFINITY }
            var current = FloatArray(n + 1) { Float.POSITIVE_INFINITY }
            previous[0] = 0f
            for (i in 1..n) {
                current.fill(Float.POSITIVE_INFINITY)
                var rowMin = Float.POSITIVE_INFINITY
                for (j in max(1, i - band)..min(n, i + band)) {
                    current[j] = hypot(ax[i - 1] - bx[j - 1], ay[i - 1] - by[j - 1]) +
                        min(previous[j - 1], min(previous[j], current[j - 1]))
                    if (current[j] < rowMin) rowMin = current[j]
                }
                if (rowMin > bound * n) return Float.POSITIVE_INFINITY
                val swap = previous
                previous = current
                current = swap
            }
            return previous[n] / n
        }
    }
}
