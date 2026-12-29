package com.kingzcheung.xime.association

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectWordLearningTest {
    @Test fun `counts survive encode and decode and the oldest drop first`() {
        val counts = WordPickCounts(limit = 3)
        counts.record("world"); counts.record("Hello"); counts.record("hello"); counts.record("theory"); counts.record("tea")
        assertEquals(2, counts.count("HELLO"))
        assertEquals(0, counts.count("world"))   // 超过 3 个，最久没选的先丢
        val back = WordPickCounts.decode(counts.encode())
        assertEquals(2, back.count("hello"))
        assertEquals(listOf("theory"), back.startingWith("th"))
    }

    @Test fun `rerank keeps the order when nothing was learned and lifts picked words`() {
        val words = listOf("the", "they", "theory")
        val cost = { w: String -> TypoCorrection.rankCost(words.indexOf(w) * 300) }
        assertEquals(words, WordPickCounts.rerank(words, WordPickCounts(), cost))
        val counts = WordPickCounts().apply { record("theory") }
        assertTrue(WordPickCounts.rerank(words, counts, cost).indexOf("theory") < 2)
    }

    @Test fun `emoji goes third and only once`() {
        val table = mapOf("dog" to "🐕", "pizza" to "🍕")
        assertEquals(listOf("dogs", "🐕", "dogma"), DirectWordEmoji.insert(listOf("dogs", "dogma"), "dog", table, 5))
        // 打到一半：第一个补全词有表情也给（piz → pizza 🍕）。
        assertEquals(listOf("pizza", "🍕", "pizzas"), DirectWordEmoji.insert(listOf("pizza", "pizzas"), "piz", table, 5))
        // 已经有表情的不再加。
        assertEquals(listOf("dogs", "😀"), DirectWordEmoji.insert(listOf("dogs", "😀"), "dog", table, 5))
        assertEquals(listOf("cats"), DirectWordEmoji.insert(listOf("cats"), "cat", table, 5))
    }
}
