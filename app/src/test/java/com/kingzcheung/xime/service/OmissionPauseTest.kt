package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmissionPauseTest {
    private fun typed(pause: OmissionPause, gapMs: Long, letters: Int, start: Long = 1_000L): Long {
        var now = start
        for (length in 1..letters) { pause.onComposition(length, now); now += gapMs }
        return now
    }

    /** 打得快的人（每键 100 ms）和没有节奏数据时仍是原来的 180 ms。 */
    @Test fun fastTypingKeepsTheOriginalPause() {
        assertEquals(180L, OmissionPause().delayMs())
        val pause = OmissionPause()
        typed(pause, 100L, 10)
        assertEquals(180L, pause.delayMs())
    }

    /** 每键 260 ms 打字时 180 ms 的停顿几乎每个键都触发补算；按节奏等到 390 ms，打字途中不再补算。 */
    @Test fun slowerTypingWaitsLongerThanItsOwnKeyGap() {
        val pause = OmissionPause()
        typed(pause, 260L, 12)
        assertEquals(390L, pause.delayMs())
        val slow = OmissionPause()
        typed(slow, 900L, 12)
        assertEquals(450L, slow.delayMs())
    }

    /** 两段拼音之间的停顿、删字、整段换掉都不算字母间隔。 */
    @Test fun onlySingleLetterStepsCountAsTypingRhythm() {
        val pause = OmissionPause()
        var now = typed(pause, 300L, 6)
        assertEquals(450L, pause.delayMs())
        pause.onComposition(0, now); now += 50L         // 上屏
        pause.onComposition(1, now); now += 2_000L      // 新拼音第一个字母不算
        pause.onComposition(2, now); now += 50L         // 2 秒的间隔是停顿，不算
        pause.onComposition(1, now); now += 50L         // 退格
        pause.onComposition(5, now); now += 50L         // 粘贴/改拼音
        pause.onComposition(4, now)
        assertEquals(450L, pause.delayMs())
    }

    /** 九键第一次问（100 ms）分数没算好：打字中等的那一段照旧，过了就勤着问，从来不比以前（再等 100 ms）晚。 */
    @Test fun asksAgainSoonOnceTheTypistHasSurelyStopped() {
        val unknown = OmissionPause()
        assertEquals(100L, unknown.askAgainMs(100L))
        assertEquals(16L, unknown.askAgainMs(200L))
        assertEquals(16L, unknown.askAgainMs(260L))
        val usual = OmissionPause()
        typed(usual, 180L, 12)
        assertEquals(100L, usual.askAgainMs(100L))
        assertEquals(70L, usual.askAgainMs(130L))
        val fast = OmissionPause()
        typed(fast, 90L, 12)
        assertEquals(35L, fast.askAgainMs(100L))
        assertEquals(16L, fast.askAgainMs(135L))
        for (asked in 0L..4_000L) for (pause in listOf(unknown, usual, fast)) assertTrue(pause.askAgainMs(asked) in 16L..100L)
    }

    /** 等了一秒还没好的是模型还在读，不用一直催。 */
    @Test fun asksSlowlyWhileTheModelLoads() = assertEquals(100L, OmissionPause().askAgainMs(1_000L))

    /** 某个长度的补算连续两次超时，之后这么长和更长的拼音不再补算；短的照常；过了重试时间再试。 */
    @Test fun slowRefineSkipsThisAndLongerInputsForAWhile() {
        val pause = OmissionPause(budgetMs = 100L, retryMs = 60_000L)
        assertTrue(pause.withinBudget(40, 0L))
        pause.onRefined(40, 400L, 9_000L)
        pause.onRefined(42, 400L, 10_000L)
        assertFalse(pause.withinBudget(40, 10_001L))
        assertFalse(pause.withinBudget(60, 10_001L))
        assertTrue(pause.withinBudget(20, 10_001L))
        assertTrue(pause.withinBudget(40, 70_001L))
    }

    /** 超了预算但算完时没有键在等（人停着在看候选）：不算慢，长句照常补算；有键等着的两次才停。 */
    @Test fun slowRefinesNobodyWaitedForDoNotSkip() {
        val pause = OmissionPause(budgetMs = 100L, retryMs = 60_000L)
        for (i in 0 until 6) pause.onRefined(40, 400L, 1_000L + i, waitedMs = 0L)
        assertTrue(pause.withinBudget(40, 2_000L))
        assertTrue(pause.withinBudget(70, 2_000L))
        pause.onRefined(40, 400L, 3_000L)
        pause.onRefined(41, 400L, 3_001L, waitedMs = 0L)
        assertTrue(pause.withinBudget(40, 3_002L))
        pause.onRefined(42, 400L, 4_000L)
        assertFalse(pause.withinBudget(40, 4_001L))
        assertTrue(pause.withinBudget(20, 4_001L))
    }

    /** 空格按下就开始算，抬手时只等了剩下那点：算得久、等得短的不停；真等了那么久的才停。 */
    @Test fun aSlowRefineThatWasWaitedForBrieflyDoesNotSkip() {
        val pause = OmissionPause(budgetMs = 100L, retryMs = 60_000L)
        for (i in 0 until 6) pause.onRefined(24, 125L, 1_000L + i, waitedMs = 80L)
        assertTrue(pause.withinBudget(24, 2_000L))
        pause.onRefined(24, 160L, 3_000L, waitedMs = 120L)
        pause.onRefined(24, 160L, 3_100L, waitedMs = 120L)
        assertFalse(pause.withinBudget(24, 3_101L))
    }

    /** 没人等的超时不清掉有人等过的那一次：中间夹着它，前后两次有人等的仍算连续。 */
    @Test fun anUnwaitedSlowRefineNeitherCountsNorClears() {
        val pause = OmissionPause(budgetMs = 100L, retryMs = 60_000L)
        pause.onRefined(33, 200L, 1_000L)
        pause.onRefined(33, 200L, 1_500L, waitedMs = 0L)
        pause.onRefined(34, 200L, 2_000L)
        assertFalse(pause.withinBudget(33, 2_001L))
        val fast = OmissionPause(budgetMs = 100L, retryMs = 60_000L)
        fast.onRefined(33, 200L, 1_000L)
        fast.onRefined(33, 20L, 1_500L, waitedMs = 0L)
        fast.onRefined(34, 200L, 2_000L)
        assertTrue(fast.withinBudget(33, 2_001L))
    }

    /** 偶尔一次超时不停：同样长度下一次不慢就当没发生过，中间隔着一次不慢的两次超时不算连续。 */
    @Test fun aSingleSlowRefineDoesNotSkip() {
        val pause = OmissionPause()
        pause.onRefined(34, 124L, 1_000L)
        assertTrue(pause.withinBudget(34, 1_001L))
        assertTrue(pause.withinBudget(60, 1_001L))
        pause.onRefined(36, 28L, 2_000L)
        pause.onRefined(33, 110L, 3_000L)
        assertTrue(pause.withinBudget(34, 3_001L))
    }

    /** 各档各算各的：平板实测的四次超时（102～128 ms）长度都不在同一档，一次也不该停。 */
    @Test fun slowRefinesOfDifferentLengthsDoNotAddUp() {
        val pause = OmissionPause()
        pause.onRefined(34, 124L, 1_000L)
        pause.onRefined(28, 110L, 2_000L)
        pause.onRefined(13, 102L, 3_000L)
        pause.onRefined(41, 128L, 4_000L)
        for (length in 4..80) assertTrue(pause.withinBudget(length, 4_001L))
    }

    /** 快的机器测不到超时，什么都不跳过。 */
    @Test fun fastRefinesNeverSkip() {
        val pause = OmissionPause()
        for (length in 4..80) pause.onRefined(length, 30L, length.toLong())
        for (length in 4..80) assertTrue(pause.withinBudget(length, 100L))
    }

    /** 过了重试时间再测得不慢，就恢复补算，之后要再连续两次超时才停。 */
    @Test fun aLaterFastRefineClearsTheBucket() {
        val pause = OmissionPause(retryMs = 60_000L)
        pause.onRefined(33, 300L, 5L)
        pause.onRefined(33, 300L, 6L)
        assertFalse(pause.withinBudget(33, 7L))
        pause.onRefined(35, 20L, 60_007L)
        assertTrue(pause.withinBudget(33, 60_008L))
        pause.onRefined(33, 300L, 60_009L)
        assertTrue(pause.withinBudget(33, 60_010L))
    }

    /** 过了重试时间再测还是慢，马上接着停，不用再等第二次（真慢的机器每个重试时间只多等一次）。 */
    @Test fun aStillSlowRefineAfterTheRetrySkipsAgainAtOnce() {
        val pause = OmissionPause(retryMs = 60_000L)
        pause.onRefined(33, 300L, 5L)
        pause.onRefined(33, 300L, 6L)
        assertTrue(pause.withinBudget(33, 60_006L))
        pause.onRefined(33, 300L, 60_007L)
        assertFalse(pause.withinBudget(33, 60_008L))
        assertFalse(pause.withinBudget(33, 120_006L))
        assertTrue(pause.withinBudget(33, 120_007L))
    }

    /** 14 键（11-20）停顿纠错查合并键的大写代表字母和 l、m；26 键照旧只查小写。 */
    @Test fun mergedKeysInputIsLookedUpOnlyOn14Keys() {
        assertTrue(pauseInputLetters("GAOlAO", merged14 = true))
        assertTrue(pauseInputLetters("BUGAOmA", merged14 = true))
        assertTrue(pauseInputLetters("nihao", merged14 = false))
        assertFalse(pauseInputLetters("GAOlAO", merged14 = false))
        // 滑出来的精确字母、分词符（滑行每一笔前面都有）、微软双拼的分号（ing）：整句照样整理。
        assertTrue(pauseInputLetters("BUGaO", merged14 = true))
        assertTrue(pauseInputLetters("BUGAO'mA", merged14 = true))
        assertTrue(pauseInputLetters("women'mingtian'jian", merged14 = false))
        assertTrue(pauseInputLetters("m;tmjm", merged14 = false))
        assertFalse(pauseInputLetters("j;t;", merged14 = false, allowSemicolon = false))
        assertFalse(pauseInputLetters("m;tm", merged14 = true))
        assertFalse(pauseInputLetters("abc123", merged14 = false))
        assertFalse(pauseInputLetters("GAO1", merged14 = true))
        // 只有合并键的代表字母算：别的大写（26 键里 Shift 打的大写）不算。
        assertFalse(pauseInputLetters("GAOW", merged14 = true))
    }

    /** 14 键双拼、自建合并键布局（12-25）：补查没做，停一下照样整理；内置 17/18 键没有整句模型，照旧不整理。 */
    @Test fun mergedKeysWithoutLookupsStillRefine() {
        fun traits(tap: com.kingzcheung.xime.settings.TapCode, merged: Boolean, slides: Boolean = merged) =
            com.kingzcheung.xime.settings.LayoutTraits("x", letterKeys = true, mergedKeys = merged, oneKeyPerLetter = !merged,
                tap = tap, slideOutLetters = slides)
        val capital = traits(com.kingzcheung.xime.settings.TapCode.MERGED_CAPITAL, true)
        val custom = traits(com.kingzcheung.xime.settings.TapCode.LOWERCASE_LETTER, true)
        val builtin18 = traits(com.kingzcheung.xime.settings.TapCode.LOWERCASE_LETTER, true, slides = false)
        val single = traits(com.kingzcheung.xime.settings.TapCode.LOWERCASE_LETTER, false)
        val double = com.kingzcheung.xime.settings.InputScheme.DOUBLE_PINYIN
        val pinyin = com.kingzcheung.xime.settings.InputScheme.PINYIN
        val wubi = com.kingzcheung.xime.settings.InputScheme.WUBI
        assertTrue(pauseRefines(false, double, capital))
        assertTrue(pauseRefines(true, pinyin, capital))
        assertFalse(pauseRefines(false, pinyin, capital))
        assertTrue(pauseRefines(true, double, single))
        assertFalse(pauseRefines(false, double, single))
        assertTrue(pauseRefines(false, pinyin, custom))
        assertTrue(pauseRefines(false, double, custom))
        assertFalse(pauseRefines(false, wubi, custom))
        assertFalse(pauseRefines(false, pinyin, builtin18))
        // 14 键双拼的编码：小鹤 zuo → zo → ZO，ming → mk → mJ（j、k 同一个键）。
        assertTrue(pauseInputLetters("ZOmJ", merged14 = true))
    }

    /** 九键一整句都用拂动打字母（12-26）：停一下也整理；数字串、点过读音以后还剩数字的，归 T9InputController。 */
    @Test fun nineKeysFlickedLettersRefineOnPause() {
        assertTrue(t9Flicked("womenquchifan"))
        assertTrue(t9Flicked("wo'men"))
        assertFalse(t9Flicked("9426"))
        assertFalse(t9Flicked("qing'426"))
        assertFalse(t9Flicked(""))
        assertFalse(t9Flicked("'"))
        assertFalse(t9Flicked("HK"))
        // 一口气打五六十个字也整理（以前到 80 个键为止，12-26）。
        assertTrue(t9Flicked("a".repeat(MAX_PAUSE_KEYS)))
        assertFalse(t9Flicked("a".repeat(MAX_PAUSE_KEYS + 1)))
    }

    /** 很长的句子慢，只停很长的：九十来个键的照样整理；短的慢了，更长的也停。 */
    @Test fun slowVeryLongSentencesLeaveShorterOnes() {
        val pause = OmissionPause()
        repeat(2) { pause.onRefined(200, 500L, 1_000L) }
        assertFalse(pause.withinBudget(200, 1_001L))
        assertTrue(pause.withinBudget(96, 1_001L))
        repeat(2) { pause.onRefined(96, 500L, 1_002L) }
        assertFalse(pause.withinBudget(150, 1_003L))
    }
}
