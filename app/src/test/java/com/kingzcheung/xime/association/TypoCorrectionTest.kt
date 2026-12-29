package com.kingzcheung.xime.association

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypoCorrectionTest {
    private val letters = "abcdefghijklmnopqrstuvwxyz"

    @Test fun `neighbours follow the phone qwerty`() {
        assertTrue(TypoCorrection.near('q', 'w'))
        assertTrue(TypoCorrection.near('s', 'z'))
        assertTrue(TypoCorrection.near('g', 'b'))
        assertFalse(TypoCorrection.near('q', 'p'))
        assertFalse(TypoCorrection.near('a', 'm'))
        assertFalse(TypoCorrection.near('a', 'a'))
    }

    @Test fun `edits rate swaps, neighbour slips and doubled letters as the smallest change`() {
        val edits = TypoCorrection.edits("teh", letters)
        assertEquals(0, edits["the"])          // 打反
        assertEquals(0, edits["tej"])          // h → j 相邻
        assertEquals(1, edits["te"])           // 多打一个
        assertEquals(1, edits["tech"])         // 漏打一个
        assertEquals(2, edits["tea"])          // h → a 不相邻
        assertFalse("teh" in edits)
        // 双字母少打、多打一个。
        assertEquals(0, TypoCorrection.edits("helo", letters)["hello"])
        assertEquals(0, TypoCorrection.edits("helllo", letters)["hello"])
    }

    private val ranks = mapOf("the" to 0, "they" to 30, "tea" to 900, "hello" to 400, "help" to 300)
    private fun rank(word: String) = ranks[word]?.let { word to it }

    @Test fun `common words with the smallest change come first`() {
        // the（打反、最常用）排在 tea（按错远处的键）前面。
        assertEquals(listOf("the", "tea"), TypoCorrection.corrections("teh", letters, completes = false, rank = ::rank))
        // helo：双字母少打一个（hello）比 o 按偏到 p（help）代价小，词频又差不多：hello 在前。
        assertEquals(listOf("hello", "help"), TypoCorrection.corrections("helo", letters, completes = false, rank = ::rank))
        assertEquals(listOf("help"), TypoCorrection.corrections("hlep", letters, completes = false, rank = ::rank))
        assertEquals(listOf("the"), TypoCorrection.corrections("teh", letters, completes = false, limit = 1, rank = ::rank))
    }

    @Test fun `no corrections for unfinished, short or rare words`() {
        // 还能补全成别的词（打到一半）：不纠正。
        assertTrue(TypoCorrection.corrections("hlep", letters, completes = true, rank = ::rank).isEmpty())
        // 一个字母太短。
        assertTrue(TypoCorrection.corrections("t", letters, completes = false, rank = ::rank).isEmpty())
        // 打的本身就是词：不纠正（它已经在第一个）。
        assertTrue(TypoCorrection.corrections("tea", letters, completes = false, rank = ::rank).isEmpty())
        // 12-14 平板：打的本身是冷门词（ot 第 5270），比它更可能的改正照样给（of），打的词仍是第一个。
        val withOt = mapOf("of" to 1, "ot" to 5270)
        assertTrue(TypoCorrection.corrections("ot", letters, completes = false) { w -> withOt[w]?.let { w to it } }.contains("of"))
        // 常用词打对了：没有比它更可能的改正，不给。
        val withOf = mapOf("of" to 1, "or" to 40)
        assertTrue(TypoCorrection.corrections("of", letters, completes = false) { w -> withOf[w]?.let { w to it } }.isEmpty())
        // 带数字、撇号的不是单词。
        assertTrue(TypoCorrection.corrections("te4h", letters, completes = false, rank = ::rank).isEmpty())
        // 冷门词不拿来纠正。
        assertEquals(listOf("the"), TypoCorrection.corrections("teh", letters, completes = false, maxRank = 500, rank = ::rank))
    }

    // 12-14 他：「为啥 time 会在 fine 前，M 和 N 距离不是更近吗」。按偏的代价按两个键的实际距离算，所有语言同一条。
    @Test fun `slip cost follows the real key distance`() {
        val mn = TypoCorrection.QWERTY.distance('m', 'n')!!
        val ft = TypoCorrection.QWERTY.distance('f', 't')!!
        assertTrue("m–n 正左右挨着，比 f–t（斜着隔一行）近", mn < ft)
        assertTrue(TypoCorrection.slipCost(mn) < TypoCorrection.slipCost(ft))
        // 远处的键封顶，不比漏打、多打便宜。
        assertEquals(TypoCorrection.FAR_KEY, TypoCorrection.slipCost(TypoCorrection.QWERTY.distance('q', 'p')), 1e-9)
        assertEquals(TypoCorrection.FAR_KEY, TypoCorrection.slipCost(null), 1e-9)
    }

    @Test fun `with the same frequency the nearer key wins - fime is fine`() {
        // 词频由前后词表（或词频）另算；这里两个词一样常用，只看键距：m→n 比 t→f 近。
        val common = mapOf("time" to 1110, "fine" to 1110, "file" to 1110)
        val ranked = TypoCorrection.corrections("fime", letters, completes = false) { w -> common[w]?.let { w to it } }
        assertEquals("fine", ranked.first())
    }

    @Test fun `the previous word ranks corrections when a context table is there`() {
        val ranks = mapOf("need" to 300, "bed" to 900, "been" to 100)
        val context = TypoCorrection.Context { previous, word -> if (previous == "the" && word == "bed") 2f else 9f }
        val after = TypoCorrection.corrections("beed", letters, completes = false, previous = "the", context = context) { w -> ranks[w]?.let { w to it } }
        assertEquals("bed", after.first())
    }

    @Test fun `run together words are split`() {
        val ranks = mapOf("thank" to 900, "you" to 10, "of" to 3, "the" to 0, "a" to 5)
        fun rank(w: String) = ranks[w]?.let { w to it }
        assertEquals(listOf("thank you"), TypoCorrection.corrections("thankyou", letters, completes = false, splits = true, rank = ::rank))
        assertEquals("of the", TypoCorrection.corrections("ofthe", letters, completes = false, splits = true, rank = ::rank).first())
        // 不开拆词时不拆。
        assertTrue(TypoCorrection.corrections("thankyou", letters, completes = false, rank = ::rank).isEmpty())
    }

    @Test fun `measured keys replace the qwerty guess`() {
        // 一块 f 和 t 挨着、m 和 n 隔得远的键盘（自建、换了排列）：按这块键盘算，fime 改成 time。
        val swapped = TypoCorrection.KeyDistance { a, b ->
            val pair = setOf(a, b)
            when (pair) { setOf('f', 't') -> 1f; setOf('m', 'n') -> 3f; else -> TypoCorrection.QWERTY.distance(a, b) }
        }
        val common = mapOf("time" to 1110, "fine" to 1110)
        val ranked = TypoCorrection.corrections("fime", letters, completes = false, keys = swapped) { w -> common[w]?.let { w to it } }
        assertEquals("time", ranked.first())
    }

    // 12-14 审计：原来只要还能补全就一个改正都不给（thr 拿不到 the），两个字母的 ot 也拿不到 of。
    @Test fun `a slip that is a third choice still shows - ot gives of after to and it`() {
        // 12-14 平板 gi7：对调（to）和正左右按偏（it）都比斜着的 t→f 便宜，最多 2 个时 of 被截掉。
        val ranks = mapOf("of" to 1, "to" to 4, "it" to 9, "ot" to 5270)
        val fixes = TypoCorrection.scored("ot", letters) { w -> ranks[w]?.let { w to it } }.map { it.first }
        assertEquals(listOf("to", "it", "of"), fixes)
        assertTrue(fixes.size <= TypoCorrection.LIMIT)
    }

    @Test fun `corrections and completions are ranked together`() {
        val ranks = mapOf("the" to 0, "of" to 1, "you" to 7, "three" to 300, "through" to 200, "throw" to 900, "touch" to 800)
        fun rank(w: String) = ranks[w]?.let { w to it }
        fun cost(w: String) = ranks[w]?.let { TypoCorrection.rankCost(it) }
        val thr = TypoCorrection.merge(listOf("through", "three", "throw"),
            TypoCorrection.scored("thr", letters, rank = ::rank), 5, ::cost)
        assertEquals("the", thr.first())
        assertEquals(listOf("through", "three", "throw"), thr.filter { it.startsWith("thr") })   // 补全词彼此先后不变
        val tou = TypoCorrection.merge(listOf("touch"), TypoCorrection.scored("tou", letters, rank = ::rank), 5, ::cost)
        assertEquals("you", tou.first())
        assertEquals("of", TypoCorrection.scored("ot", letters, rank = ::rank).first().first)
        // 没有改正词时补全原样。
        assertEquals(listOf("three"), TypoCorrection.merge(listOf("three"), emptyList(), 5, ::cost))
    }
}
