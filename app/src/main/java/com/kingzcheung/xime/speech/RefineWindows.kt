package com.kingzcheung.xime.speech

/**
 * 第三遍精修按「窗口」送 Qwen3-ASR：相邻几段初稿合起来不超过 [MAX_WINDOW_MS] 一次识别，再按各段初稿把结果切回各段。
 *
 * 电脑上同一段 10 分钟音频（81 段，中位 6.4 秒）实测：逐段送和合成 ≤20 秒窗口送耗时相同，
 * 合并后上下文更长，错字率 4.03% → 3.60%；用户热词在每次调用的提示里只出现一次，窗口越长摊得越薄。
 */
internal object RefineWindows {
    const val MAX_WINDOW_MS = 20_000L
    /** 窗口内两段之间垫的静音（毫秒），免得两句话的尾音和开头粘在一起。 */
    const val GAP_MS = 200L
    private const val MAX_ALIGN_CELLS = 400_000L
    private const val PUNCT = "，。！？、；：,.!?;:…"

    /** 把依次排好的若干段按时长分组，每组总时长不超过 [maxMs]；单段超过上限的自成一组。 */
    fun <T> group(items: List<T>, durationMs: (T) -> Long, maxMs: Long = MAX_WINDOW_MS): List<List<T>> {
        val out = ArrayList<List<T>>()
        var cur = ArrayList<T>()
        var sum = 0L
        for (item in items) {
            val d = durationMs(item).coerceAtLeast(0L)
            if (cur.isNotEmpty() && sum + d > maxMs) {
                out += cur
                cur = ArrayList()
                sum = 0L
            }
            cur += item
            sum += d
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /**
     * 把一个窗口的精修结果 [refined] 按各段初稿 [drafts] 切成同样多份。
     * 按字符最长公共子序列对齐：初稿里两段的分界落在精修稿里对应的位置；
     * 分界附近精修稿多出来、对不上的字，先找标点断开，没有标点就按两边各自没对上的字数比例分。
     * 只影响字归到哪一段（时间戳），全文不增不减。
     */
    fun splitByDrafts(drafts: List<String>, refined: String): List<String> {
        if (drafts.isEmpty()) return emptyList()
        if (drafts.size == 1) return listOf(refined.trim())
        val d = drafts.joinToString("")
        val w = refined
        if (w.isEmpty()) return drafts.map { "" }
        val bounds = drafts.runningFold(0) { acc, s -> acc + s.length }.drop(1).dropLast(1)
        if (d.isEmpty() || d.length.toLong() * w.length > MAX_ALIGN_CELLS) return proportional(drafts, w)

        val pairs = lcsPairs(d, w)
        val cuts = IntArray(bounds.size)
        var prevCut = 0
        for ((k, b) in bounds.withIndex()) {
            val left = pairs.lastOrNull { it.first < b }
            val right = pairs.firstOrNull { it.first >= b }
            val gapStart = (left?.second?.plus(1)) ?: 0
            val gapEnd = right?.second ?: w.length // 切点可取 [gapStart, gapEnd]
            var cut = if (gapEnd <= gapStart) {
                gapStart.coerceAtMost(gapEnd.coerceAtLeast(0))
            } else {
                // 对不上的这一截里有标点：在第一个标点之后断开（句末标点归前一段）。
                val punct = (gapStart until gapEnd).firstOrNull { w[it] in PUNCT }
                if (punct != null) {
                    var p = punct + 1
                    while (p < gapEnd && w[p] in PUNCT) p++
                    p
                } else {
                    val tail = (b - ((left?.first ?: -1) + 1)).coerceAtLeast(0) // 前一段末尾没对上的字数
                    val head = ((right?.first ?: d.length) - b).coerceAtLeast(0) // 后一段开头没对上的字数
                    val gap = gapEnd - gapStart
                    gapStart + if (tail + head == 0) gap / 2 else (gap * tail + (tail + head) / 2) / (tail + head)
                }
            }
            cut = cut.coerceIn(prevCut, w.length)
            cuts[k] = cut
            prevCut = cut
        }
        val out = ArrayList<String>(drafts.size)
        var start = 0
        for (c in cuts) {
            out += w.substring(start, c).trim()
            start = c
        }
        out += w.substring(start).trim()
        return out
    }

    private fun proportional(drafts: List<String>, w: String): List<String> {
        val total = drafts.sumOf { it.length }.coerceAtLeast(1)
        val out = ArrayList<String>()
        var acc = 0
        var start = 0
        for ((i, s) in drafts.withIndex()) {
            acc += s.length
            val end = if (i == drafts.lastIndex) w.length else (w.length.toLong() * acc / total).toInt().coerceIn(start, w.length)
            out += w.substring(start, end).trim()
            start = end
        }
        return out
    }

    /** 字符级最长公共子序列的配对 (初稿下标, 精修稿下标)，按位置递增。忽略英文大小写。 */
    private fun lcsPairs(a: String, b: String): List<Pair<Int, Int>> {
        val n = a.length
        val m = b.length
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i].equals(b[j], ignoreCase = true)) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val pairs = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i].equals(b[j], ignoreCase = true) -> { pairs += i to j; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return pairs
    }
}
