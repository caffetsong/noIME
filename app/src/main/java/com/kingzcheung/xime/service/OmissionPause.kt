package com.kingzcheung.xime.service

/**
 * 26 键全拼「停顿补算」（漏键/打反纠错）什么时候算、算不算。补算占着引擎线程，算的时候退格和下一个键都要排队等它。
 *
 * - 停顿按这个人自己的打字节奏算：最近几次字母间隔中位数的 1.5 倍，至少 180 ms（原来的固定值），至多 450 ms。
 *   打得慢的人（每键 200～400 ms）原来几乎每个键后都要补算一次，下一个键得等它算完；现在只在真停下来时算。
 * - 补算耗时随拼音长度上涨（长句一次能到几十上百毫秒），同样长度还跟这一串打错了多少有关。本机实测某个长度的补算
 *   连续 [slowRuns] 次超过 [budgetMs]、而且**算的时候有键在等它**，之后 [retryMs] 内这么长及更长的拼音不再补算，
 *   停手后按退格不用等它。只超一次不停：偶尔一次刚过预算就停，会把之后 [retryMs] 里本来不慢的补算也一起停掉。
 *   过了 [retryMs] 再试，还超就接着停，不超才恢复。快的机器测不到超时，行为不变。
 * - 超了预算、但算完时没有键在排队（人真停下来在看候选），谁也没等，不算慢（12-22）：以前这样也算，慢一些的手机上
 *   长句的补算常被停掉，14 键、双拼长句就只剩没整理的首选。公开对话 10820 句（云端主机引擎）按补算耗时放慢 1.5 倍
 *   套以前的规则，14 键首选对 78.5% → 70.7%、双拼 81.6% → 76.8%（平板实测的长句补算在 102～128 ms）。
 * - 有键在等的，按它真等了多久算（12-23）：空格一按下就开始补算，抬手时已经算了一截，真等的只有剩下那点。以前按整段算，
 *   补算 120 ms 的手机上连着两次「打完马上按空格」，这么长的句子就五分钟不再整理，空格上屏的又是没整理的那句
 *   （模拟器 51200461461、51207895573）。
 *
 * 只在主线程调用。时间都是 uptime 毫秒。
 */
internal class OmissionPause(
    private val minDelayMs: Long = 180L,
    private val maxDelayMs: Long = 450L,
    private val budgetMs: Long = 100L,
    private val retryMs: Long = 5 * 60_000L,
    private val slowRuns: Int = 2,
) {
    private val gaps = LongArray(8)
    private var gapCount = 0
    private var nextGap = 0
    private var lastLength = 0
    private var lastAt = 0L

    // 每 8 个字母一档：连续超时了几次（记到 slowRuns 为止），和最近一次超时的时间。
    private val slowCount = IntArray(BUCKETS)
    private val slowAt = LongArray(BUCKETS)

    /** 拼音变了：长度正好加 1 记一次字母间隔；隔了 [MAX_GAP_MS] 以上算停顿，不进节奏。 */
    fun onComposition(length: Int, now: Long) {
        val gap = now - lastAt
        if (lastLength > 0 && length == lastLength + 1 && gap in 1..MAX_GAP_MS) {
            gaps[nextGap] = gap
            nextGap = (nextGap + 1) % gaps.size
            if (gapCount < gaps.size) gapCount++
        }
        lastLength = length
        lastAt = now
    }

    fun delayMs(): Long {
        if (gapCount < 3) return minDelayMs
        return (medianGap() * 3 / 2).coerceIn(minDelayMs, maxDelayMs)
    }

    /**
     * 九键：停下来 [askedAfterMs] 时问过一次，整句的分数后台还没算好，隔多久再问（12-25）。以前一律再等 100 毫秒，
     * 分数在 105 毫秒算好的也要等到 200 毫秒才整理。现在过了「真停下来」那个点就勤着问，算好就整理。
     * 那个点是这个人字母间隔的 1.5 倍，最多 [SURELY_PAUSED_MS]（以前就是这时候问第二次，不比以前晚）：再早多半还在打字，
     * 整理了首选也是白跳一下。等了一秒还没好的是模型还在读，慢慢问。
     */
    fun askAgainMs(askedAfterMs: Long): Long {
        if (askedAfterMs >= LOADING_MS) return 100L
        val paused = if (gapCount < 3) SURELY_PAUSED_MS else (medianGap() * 3 / 2).coerceAtMost(SURELY_PAUSED_MS)
        return (paused - askedAfterMs).coerceIn(ASK_AGAIN_MS, 100L)
    }

    private fun medianGap(): Long = gaps.copyOf(gapCount).also { it.sort() }[gapCount / 2]

    /** 这么长的拼音现在补不补算：同档或更短的档连续超过预算、还没到重试时间就不补。 */
    fun withinBudget(length: Int, now: Long): Boolean {
        for (bucket in 0..bucket(length)) {
            if (slowCount[bucket] >= slowRuns && now - slowAt[bucket] < retryMs) return false
        }
        return true
    }

    /**
     * 补算实际耗时（只算引擎里的时间，不含排队）。没超预算就把这一档连续超时的次数清掉。
     * [waitedMs]：算完时排在它后面的键（字母、退格、空格……）等了多久，没有就是 0。超了预算、但没人等到预算那么久的，
     * 这一档的记录不动。
     */
    fun onRefined(length: Int, elapsedMs: Long, now: Long, waitedMs: Long = elapsedMs) {
        val bucket = bucket(length)
        if (elapsedMs > budgetMs && waitedMs <= budgetMs) return
        if (elapsedMs > budgetMs) {
            if (slowCount[bucket] < slowRuns) slowCount[bucket]++
            slowAt[bucket] = now
        } else {
            slowCount[bucket] = 0
        }
    }

    private fun bucket(length: Int) = (length / 8).coerceIn(0, BUCKETS - 1)

    private companion object {
        /** 到 [MAX_PAUSE_KEYS] 为止每 8 个键一档：两百键的慢，不连累一百键的。 */
        const val BUCKETS = MAX_PAUSE_KEYS / 8 + 1
        const val MAX_GAP_MS = 1500L
        const val SURELY_PAUSED_MS = 200L
        const val ASK_AGAIN_MS = 16L
        const val LOADING_MS = 1_000L
    }
}
