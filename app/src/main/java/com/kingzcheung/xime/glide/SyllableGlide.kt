package com.kingzcheung.xime.glide

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 中文滑行按音节逐键识别（#294：小鹤双拼划「yb du yi」印度一，词表里没有这个词，整词比对把它挤成别的词，看起来吞字）。
 *
 * 只要求划过的键能切成一串合法音节（双拼两键一音节，全拼按音节表），在轨迹上找一串「命中点」：
 * 命中点离键中心越近越好，两个命中点之间的轨迹要贴着两键中心的连线走（拐弯处必须是一个键），
 * 每多认一个键、每多一段都要付一点代价（直线路过的键不算）。交给 [GlideDecoder] 与词表结果一起排序，
 * 最后照常交给 Rime 组句。连按同一个键（双拼 ii = chi）在同一处算两次，另付 [REPEAT_COST]。
 *
 * 一笔划几个词（2026-11-28，他：「看看现在的 这 5 个字划不出来」）：原来每一段只能是一个音节、只按音节常不常用算，
 * 手指偏一个键就成了别的音节（kan kan xian zao se、xi dan zai），四个字一笔首选只有一半对，五个字一成。
 * 给了 [words]（滑行词表的编码，常用的在前）后，一段也可以是词表里的一个整词，整词只付一次段的代价，
 * 比同样几个音节各付一次便宜，所以「xian zai」「zhi dao」这样的词会压过键位相近的零散音节。
 * 搜索改成每个轨迹位置只留代价最小的 [BEAM] 个状态（词的前缀很多，逐个都留算不过来）。
 *
 * 坐标单位与 [GlideDecoder] 一样是键宽。
 */
class SyllableGlide(
    private val keyboard: GlideKeyboard,
    syllables: List<String>,
    words: List<String> = emptyList(),
    /** 同键连按（如九键 shi=744、zhe+dui=943384）每次附加的几何代价；26 键默认 KEY_COST + REPEAT_COST，九键大键同键连按无额外位移应大幅降低。 */
    private val repeatStepCost: Float = KEY_COST + REPEAT_COST,
) {
    // 同一布局可以按不同顺序注册键。等距时沿固定顺序扩展，不能让 Compose 注册顺序决定回溯路径。
    private val keys: CharArray = keyboard.centers.keys.sorted().toCharArray()
    private val keyX = FloatArray(keys.size) { keyboard.centers.getValue(keys[it]).first / keyboard.keyUnit }
    private val keyY = FloatArray(keys.size) { keyboard.centers.getValue(keys[it]).second / keyboard.keyUnit }

    /** 前缀树：0 号是根。[nodeKey] 为该节点的键号，[endCost] 非空表示到这里是一个完整的音节或词（一段）。 */
    private val nodeKey: IntArray
    private val nodeChar: CharArray
    private val endCost: FloatArray
    /** 子节点按节点连续存放：[childStart][node] 到 [childStart][node + 1] 之间是它的子节点（[childKey] 键号、[childNode] 节点号）。 */
    private val childStart: IntArray
    private val childKey: IntArray
    private val childNode: IntArray

    init {
        val keyOf = HashMap<Char, Int>()
        keys.forEachIndexed { index, c -> keyOf[c] = index }
        val chars = ArrayList<Char>(); val kids = ArrayList<HashMap<Int, Int>>(); val costs = ArrayList<Float>()
        chars += ' '; kids += HashMap(); costs += Float.NaN
        fun add(code: String, cost: Float) {
            var node = 0
            for (c in code) {
                val key = keyOf.getValue(c)
                node = kids[node].getOrPut(key) {
                    chars += c; kids += HashMap(); costs += Float.NaN
                    chars.size - 1
                }
            }
            if (costs[node].isNaN() || cost < costs[node]) costs[node] = cost
        }
        fun usable(code: String) = code.isNotEmpty() && code.all { keyOf.containsKey(it) }
        // 一段的代价按它在滑行词表里排第几算（词表按常用程度排，音节和词排在同一张表里）：SEGMENT_COST + SEGMENT_PRIOR × ln(名次 + 1)，
        // 相当于「越常用的段越可能」。词表里没有的音节按排在最后算。
        val listed = words.filter(::usable).distinct()
        val rare = SEGMENT_COST + SEGMENT_PRIOR * ln(listed.size + 2.0).toFloat()
        listed.forEachIndexed { rank, word -> add(word, SEGMENT_COST + SEGMENT_PRIOR * ln(rank + 2.0).toFloat()) }
        val distinct = syllables.filter(::usable).distinct()
        if (listed.isEmpty()) {
            // 没给词表（旧用法）：只按音节表里的先后，代价从 SYLLABLE_COST 到 SYLLABLE_COST + SYLLABLE_PRIOR。
            val logMax = ln(distinct.size + 1.0).toFloat()
            distinct.forEachIndexed { rank, syllable -> add(syllable, SYLLABLE_COST + SYLLABLE_PRIOR * ln(rank + 2.0).toFloat() / logMax) }
        } else {
            distinct.forEach { syllable -> add(syllable, rare) }
        }
        val count = chars.size
        nodeChar = CharArray(count) { chars[it] }
        nodeKey = IntArray(count) { if (it == 0) -1 else keyOf.getValue(chars[it]) }
        endCost = FloatArray(count) { costs[it] }
        childStart = IntArray(count + 1)
        for (node in 0 until count) childStart[node + 1] = childStart[node] + kids[node].size
        childKey = IntArray(childStart[count]); childNode = IntArray(childStart[count])
        for (node in 0 until count) {
            var at = childStart[node]
            for ((key, child) in kids[node]) { childKey[at] = key; childNode[at] = child; at++ }
        }
    }

    private fun child(node: Int, key: Int): Int {
        for (at in childStart[node] until childStart[node + 1]) if (childKey[at] == key) return childNode[at]
        return -1
    }

    /** 一个轨迹位置上的状态：前缀树节点 → 到这里的最小代价和上一个命中点（位置、节点）。开放寻址，不装箱。 */
    private class Frontier {
        var nodes = IntArray(64); var costs = FloatArray(64); var fromI = IntArray(64); var fromNode = IntArray(64)
        var size = 0
        private var table = IntArray(128) { -1 }

        fun slot(node: Int): Int {
            var at = (node * -0x61c88647) ushr 1 and (table.size - 1)
            while (true) {
                val s = table[at]
                if (s < 0) return -1
                if (nodes[s] == node) return s
                at = at + 1 and (table.size - 1)
            }
        }

        fun put(node: Int, cost: Float, i: Int, previous: Int) {
            val s = slot(node)
            if (s >= 0) {
                if (cost < costs[s]) { costs[s] = cost; fromI[s] = i; fromNode[s] = previous }
                return
            }
            if (size == nodes.size) {
                nodes = nodes.copyOf(size * 2); costs = costs.copyOf(size * 2); fromI = fromI.copyOf(size * 2); fromNode = fromNode.copyOf(size * 2)
            }
            nodes[size] = node; costs[size] = cost; fromI[size] = i; fromNode[size] = previous
            if ((size + 1) * 2 > table.size) {
                table = IntArray(table.size * 2) { -1 }
                for (index in 0 until size) insert(index)
            }
            insert(size)
            size++
        }

        private fun insert(index: Int) {
            var at = (nodes[index] * -0x61c88647) ushr 1 and (table.size - 1)
            while (table[at] >= 0) at = at + 1 and (table.size - 1)
            table[at] = index
        }

        /** 第 [keep] 小的代价；状态不到 [keep] 个时为正无穷。只用来决定哪些状态接着往后走，状态本身都留着（回溯要查）。 */
        fun threshold(keep: Int): Float {
            if (size <= keep) return Float.POSITIVE_INFINITY
            val sorted = costs.copyOf(size)
            sorted.sort()
            return sorted[keep - 1]
        }
    }

    /** 最多 [limit] 串编码，按代价从小到大；轨迹太短或切不成音节时为空。 */
    fun decode(xs: FloatArray, ys: FloatArray, limit: Int = 3, ts: LongArray? = null): List<String> {
        if (limit <= 0 || xs.size < 2 || xs.size != ys.size) return emptyList()
        val unit = keyboard.keyUnit
        val rawX = FloatArray(xs.size) { xs[it] / unit }
        val rawY = FloatArray(ys.size) { ys[it] / unit }
        return decodePath(rawX, rawY, limit, ts).codes
    }

    internal class Result(val codes: List<String>, val timed: Boolean = false)

    /** 输入单位为键格。只有实际用上速度证据的路径才参与长句复核。 */
    internal fun decodePath(rawX: FloatArray, rawY: FloatArray, limit: Int, ts: LongArray?, relaxed: Boolean = false): Result {
        val (px, py) = resampleByStep(rawX, rawY)
        val n = px.size
        val step = if (n > 1) pathLength(px, py) / (n - 1) else 0f
        if (n < 2) return Result(emptyList())
        // 手指整笔往一个方向偏（多数人偏低一点）：先认一遍，量出各命中点离键中心平均偏了多少，把轨迹挪回去再认一遍。
        // 键少的短笔画偏移量不准，不挪。
        val offset = FloatArray(2) { Float.NaN }
        val first = search(px, py, step, limit, offset, null, relaxed)
        if (offset[0].isNaN()) return Result(first)
        // 第一遍只估计几何偏移，避免把手速与笔画的整体偏差混在一起。
        val timing = ts?.let { timingEvidence(rawX, rawY, it, n) }
        if (timing == null && offset[0] == 0f && offset[1] == 0f) return Result(first)
        val second = search(FloatArray(n) { px[it] - offset[0] }, FloatArray(n) { py[it] - offset[1] }, step, limit, null, timing, relaxed)
        return if (second.isEmpty()) Result(first) else Result(second, timing != null)
    }

    /** 命中至少 [OFFSET_MIN_HITS] 个键才写入平均偏移。零偏移也是有效估计。 */
    private fun search(px: FloatArray, py: FloatArray, step: Float, limit: Int, offset: FloatArray?, timing: FloatArray?, relaxed: Boolean = false): List<String> {
        val n = px.size
        val hitRadius = if (relaxed) RELAXED_HIT_RADIUS else HIT_RADIUS
        val straightTol = if (relaxed) RELAXED_STRAIGHT_TOLERANCE else STRAIGHT_TOLERANCE
        // 每个轨迹点附近的键（键号）。
        val nearKeys = Array(n) { i ->
            keys.indices.filter { k -> dist(px[i], py[i], keyX[k], keyY[k]) <= hitRadius }.toIntArray()
        }
        val hitCosts = Array(n) { i ->
            FloatArray(nearKeys[i].size) { at ->
                val key = nearKeys[i][at]
                val position = dist(px[i], py[i], keyX[key], keyY[key])
                val tempo = timing?.get(i) ?: 0f
                HIT_WEIGHT * position - tempo * (if (tempo < 0f) .85f else .75f)
            }
        }
        // 从 i 出发轨迹大致还是直线的最远位置：两命中点之间只能是一段直线，拐弯处要另起一键。
        val straightUntil = IntArray(n) { i ->
            var j = i + 1
            while (j < n && maxDeviation(px, py, i, j) <= straightTol &&
                (j - i) * step - dist(px[i], py[i], px[j], py[j]) <= straightTol) j++
            j - 1
        }
        val frontiers = Array(n) { Frontier() }
        // 从 (i, node) 认到 j 处的 key 键：接着当前这一段，或当前这一段已完整时另起一段。
        fun relax(i: Int, node: Int, j: Int, key: Int, value: Float) {
            val target = frontiers[j]
            val next = child(node, key)
            if (next >= 0) target.put(next, value, i, node)
            if (!endCost[node].isNaN()) {
                val start = child(0, key)
                if (start >= 0) target.put(start, value + endCost[node], i, node)
            }
        }
        for (at in nearKeys[0].indices) {
            val k = nearKeys[0][at]
            val node = child(0, k)
            if (node >= 0) frontiers[0].put(node, hitCosts[0][at], -1, -1)
        }
        // 一处命中位置最多有 BEAM 个前缀，却只有附近几个键。相同起点、起键到后续各键的
        // 几何代价与词典前缀无关。只为当前起点缓存，下一点复用同一批数组，保留原有扩展与加法顺序。
        val edgeCount = nearKeys.sumOf { it.size }
        val rows = Array(nearKeys.maxOf { it.size }) { FloatArray(edgeCount) }
        val rowByKey = IntArray(keys.size)
        val skipped = FloatArray(n)
        for (i in 0 until n) {
            val here = frontiers[i]
            if (here.size == 0) continue
            // 连按同一个键：位置不动，再认一次（最多连着两次）。
            var from = 0
            repeat(2) {
                val end = here.size
                val limitCost = here.threshold(BEAM)
                for (s in from until end) {
                    val value = here.costs[s]
                    if (value <= limitCost) relax(i, here.nodes[s], i, nodeKey[here.nodes[s]], value + repeatStepCost)
                }
                from = end
            }
            val limitCost = here.threshold(BEAM)
            val reach = straightUntil[i]
            // 跨过慢点的代价只由起止帧决定，同一段的所有候选键共用。
            if (timing != null) {
                skippedSlowdowns(timing, step, i, reach, skipped)
            }
            rowByKey.fill(-1)
            var used = 0
            for (s in 0 until here.size) {
                val value = here.costs[s]
                if (value > limitCost) continue
                val node = here.nodes[s]
                val k = nodeKey[node]
                val fill = rowByKey[k] < 0
                if (fill) rowByKey[k] = used++
                val costs = rows[rowByKey[k]]
                var edge = 0
                for (j in i + 1..reach) {
                    for (at in nearKeys[j].indices) {
                        val next = nearKeys[j][at]
                        if (next == k) continue
                        if (fill) costs[edge] = segmentCost(px, py, i, j, k, next, step) + skipped[j]
                        relax(i, node, j, next, value + costs[edge++] + KEY_COST + hitCosts[j][at])
                    }
                }
            }
        }
        val last = frontiers[n - 1]
        val ends = (0 until last.size).filter { !endCost[last.nodes[it]].isNaN() }
            .sortedWith(compareBy<Int> { last.costs[it] + endCost[last.nodes[it]] }.thenBy { last.nodes[it] })
        val codes = LinkedHashSet<String>()
        for (end in ends) {
            codes += backtrack(frontiers, n - 1, last.nodes[end])
            if (codes.size >= limit) break
        }
        if (offset != null) {
            if (ends.isNotEmpty()) {
                var hits = 0; var dx = 0f; var dy = 0f
                var i = n - 1
                var node = last.nodes[ends[0]]
                while (node > 0) {
                    val key = nodeKey[node]
                    dx += px[i] - keyX[key]; dy += py[i] - keyY[key]; hits++
                    val slot = frontiers[i].slot(node)
                    if (slot < 0 || frontiers[i].fromI[slot] < 0) break
                    val previous = frontiers[i].fromNode[slot]
                    i = frontiers[i].fromI[slot]; node = previous
                }
                if (hits >= OFFSET_MIN_HITS) {
                    offset[0] = (dx / hits).coerceIn(-OFFSET_MAX, OFFSET_MAX); offset[1] = (dy / hits).coerceIn(-OFFSET_MAX, OFFSET_MAX)
                }
            }
        }
        return codes.toList()
    }

    private fun backtrack(frontiers: Array<Frontier>, last: Int, end: Int): String {
        val letters = StringBuilder()
        var i = last
        var node = end
        while (node > 0) {
            letters.append(nodeChar[node])
            val slot = frontiers[i].slot(node)
            if (slot < 0) break
            val previousI = frontiers[i].fromI[slot]
            val previousNode = frontiers[i].fromNode[slot]
            if (previousI < 0) break
            i = previousI; node = previousNode
        }
        return letters.reverse().toString()
    }

    /**
     * i..j 之间各点到两键中心连线的距离按步长累加（偏离的面积），再加上轨迹比弦长多走的路：
     * 沿同一条线折返（y→u→y）离连线不远，只有多走的路看得出来，折返处必须认一个键。
     */
    private fun segmentCost(px: FloatArray, py: FloatArray, i: Int, j: Int, a: Int, b: Int, step: Float): Float {
        var sum = 0f
        for (m in i + 1 until j) sum += pointToSegment(px[m], py[m], keyX[a], keyY[a], keyX[b], keyY[b])
        val detour = ((j - i) * step - dist(px[i], py[i], px[j], py[j])).coerceAtLeast(0f)
        return SEGMENT_WEIGHT * sum * step + DETOUR_WEIGHT * detour
    }

    /** 距两端越近，慢点越可能就是端点本身。距终点超过 0.8 键后权重不再变，复用前缀最大值。 */
    private fun skippedSlowdowns(timing: FloatArray, step: Float, start: Int, end: Int, out: FloatArray) {
        var settled = 0f
        var next = start + 1
        for (j in start + 1..end) {
            while (next < j && (j - next) * step >= .8f) {
                settled = maxOf(settled, timing[next] * separation((next - start) * step))
                next++
            }
            var slow = settled
            for (m in next until j) {
                slow = maxOf(slow, timing[m] * separation(minOf(m - start, j - m) * step))
            }
            out[j] = 1.8f * slow
        }
    }

    private fun separation(distance: Float) = ((distance - .25f) / .55f).coerceIn(0f, 1f)

    /**
     * 沿原始弧长插值查询通过相邻两帧所用的时间。与两侧的快速移动比较，
     * 慢点支持命中，快速路过的键不应被随意插进编码。时间不完整或过于稀疏时保留原路径。
     */
    private fun timingEvidence(x: FloatArray, y: FloatArray, ts: LongArray, n: Int): FloatArray? {
        if (ts.size != x.size || ts.size < 12 || n < 12 || ts.last() <= ts.first()) return null
        val arc = FloatArray(x.size)
        for (i in 1 until x.size) {
            if (ts[i] < ts[i - 1]) return null
            arc[i] = arc[i - 1] + dist(x[i - 1], y[i - 1], x[i], y[i])
        }
        val step = arc.last() / (n - 1)
        if (step < .01f || arc.last() > ts.size * .6f) return null
        var cursor = 1
        fun time(at: Float): Float {
            while (cursor < arc.lastIndex && arc[cursor] < at) cursor++
            val delta = arc[cursor] - arc[cursor - 1]
            val fraction = if (delta > 0f) ((at - arc[cursor - 1]) / delta).coerceIn(0f, 1f) else 0f
            return (ts[cursor - 1] - ts[0]).toFloat() + (ts[cursor] - ts[cursor - 1]) * fraction
        }
        val timeAt = FloatArray(n) { time(it * step) }
        val span = FloatArray(n)
        for (i in 1 until n - 1) span[i] = timeAt[i + 1] - timeAt[i - 1]
        val typical = span.copyOf().apply { sort() }[n / 2]
        if (typical <= 0f) return null
        val radius = maxOf(2, (1.6f / step).toInt())
        val bias = FloatArray(n)
        var strong = 0
        for (i in 3 until n - 3) {
            var left = typical
            var right = typical
            for (j in maxOf(2, i - radius) until i) left = minOf(left, span[j])
            for (j in i + 1..minOf(n - 3, i + radius)) right = minOf(right, span[j])
            val local = maxOf(typical * .5f, (left + right) * .5f)
            val ratio = span[i] / local
            bias[i] = ((ratio - 1.55f) / 1.55f).coerceIn(-.5f, 1f)
            if (bias[i] >= .55f) strong++
        }
        return bias.takeIf { strong >= 2 }
    }

    companion object {
        /** 重采样步长（键宽）；轨迹很长时放大，点数不超过 [MAX_POINTS]。 */
        const val STEP = 0.25f
        const val MAX_POINTS = 120
        /** 命中点离键中心最远多少（键格）。 */
        const val HIT_RADIUS = 1.0f
        private const val RELAXED_HIT_RADIUS = 1.6f
        const val HIT_WEIGHT = 1.5f
        const val SEGMENT_WEIGHT = 1.5f
        /** 每认一个键的代价：直线路过的键不该算进来。 */
        const val KEY_COST = 0.45f
        const val REPEAT_COST = 0.6f
        const val DETOUR_WEIGHT = 3.0f
        const val SYLLABLE_COST = 0.2f
        const val SYLLABLE_PRIOR = 0.6f
        /**
         * 给了词表时一段（词表里的一个词或音节）的代价：SEGMENT_COST + SEGMENT_PRIOR × ln(它在词表里的名次 + 1)。
         * 2026-11-28 用仿真人轨迹（glide_bench 的模拟器）调的：常用句一笔 4 个字首选 55% → 88%、5 个字 12% → 80%，
         * 没参与调参的冷门句 4 个字 23% → 53%、5 个字 11% → 40%；单个词的考卷 1200 条不变（词表外的词 21% → 35%）。
         */
        const val SEGMENT_COST = 0.5f
        const val SEGMENT_PRIOR = 0.7f
        /** 两命中点之间轨迹离弦的最大距离（键格），超过就是拐了弯。原来 0.5，长笔画里手抖一下就断，11-28 放到 0.7。 */
        const val STRAIGHT_TOLERANCE = 0.7f
        private const val RELAXED_STRAIGHT_TOLERANCE = 1.25f
        /** 每个轨迹位置接着往后走的状态数。 */
        const val BEAM = 96
        /** 命中点至少这么多个才按平均偏移把轨迹挪回去再认一遍；最多挪这么远（键宽）。 */
        const val OFFSET_MIN_HITS = 6
        const val OFFSET_MAX = 0.6f

        private fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = ax - bx; val dy = ay - by
            return sqrt(dx * dx + dy * dy)
        }

        private fun pointToSegment(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val vx = bx - ax; val vy = by - ay
            val length = vx * vx + vy * vy
            val t = if (length <= 0f) 0f else (((x - ax) * vx + (y - ay) * vy) / length).coerceIn(0f, 1f)
            return dist(x, y, ax + t * vx, ay + t * vy)
        }

        private fun pathLength(xs: FloatArray, ys: FloatArray): Float {
            var total = 0f
            for (i in 1 until xs.size) total += dist(xs[i - 1], ys[i - 1], xs[i], ys[i])
            return total
        }

        private fun maxDeviation(px: FloatArray, py: FloatArray, i: Int, j: Int): Float {
            var worst = 0f
            for (m in i + 1 until j) worst = max(worst, pointToSegment(px[m], py[m], px[i], py[i], px[j], py[j]))
            return worst
        }

        /** 按弧长每 [STEP] 取一点（首尾必取）。 */
        internal fun resampleByStep(xs: FloatArray, ys: FloatArray): Pair<FloatArray, FloatArray> {
            val total = pathLength(xs, ys)
            val step = max(STEP, total / (MAX_POINTS - 1))
            val count = max(2, (total / step).toInt() + 1)
            return GlideDecoder.resampleTo(xs, ys, count)
        }
    }
}
