package com.kingzcheung.xime.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubaoImeResultMergerTest {

    private fun frame(vararg items: String): String = """{"results":[${items.joinToString(",")}]}"""
    private fun item(
        text: String,
        index: Int,
        start: Double,
        interim: Boolean = true,
        vadFinished: Boolean = false,
        nonstream: Boolean = false,
    ): String = buildString {
        append("{")
        append("\"text\":\"").append(text).append("\",")
        append("\"index\":").append(index).append(",")
        append("\"start_time\":").append(start).append(",")
        append("\"end_time\":").append(start + 1.0).append(",")
        append("\"is_interim\":").append(interim).append(",")
        append("\"is_vad_finished\":").append(vadFinished)
        if (nonstream) append(",\"extra\":{\"nonstream_result\":true}")
        append("}")
    }

    @Test
    fun singleSegmentRevisionsReplaceAndShowLatest() {
        val m = DoubaoImeResultMerger()
        assertEquals("今天天", m.accept(frame(item("今天天", 0, 0.0))))
        // is_interim=false 但没有 is_vad_finished：两遍结果，还会继续修订
        assertEquals("今天天气", m.accept(frame(item("今天天气", 0, 0.0, interim = false))))
        assertEquals("今天天气不错", m.accept(frame(item("今天天气不错", 0, 0.0))))
        assertEquals(
            "今天天气不错。",
            m.accept(frame(item("今天天气不错。", 0, 0.0, interim = false, vadFinished = true)))
        )
    }

    @Test
    fun multipleSegmentsConcatenateInOrder() {
        val m = DoubaoImeResultMerger()
        m.accept(frame(item("你好。", 0, 0.0, interim = false, vadFinished = true)))
        assertEquals("你好。世界", m.accept(frame(item("世界", 1, 1.2))))
        assertEquals(
            "你好。世界。",
            m.accept(frame(item("世界。", 1, 1.2, interim = false, vadFinished = true)))
        )
    }

    @Test
    fun multipleResultsInOneFrameAreAllProcessed() {
        val m = DoubaoImeResultMerger()
        val out = m.accept(
            frame(
                item("第一句。", 0, 0.0, interim = false, vadFinished = true),
                item("第二句", 1, 1.5)
            )
        )
        assertEquals("第一句。第二句", out)
    }

    @Test
    fun emptyFinalDoesNotClearTheSegment() {
        val m = DoubaoImeResultMerger()
        m.accept(frame(item("你好。", 0, 0.0, interim = false, vadFinished = true)))
        m.accept(frame(item("世界", 1, 1.0)))
        assertEquals("你好。世界", m.accept(frame(item("", 1, 1.0, interim = false, vadFinished = true))))
        // 之后仍能补上这一段
        assertEquals("你好。世界。", m.accept(frame(item("世界。", 1, 1.0, interim = false, vadFinished = true))))
    }

    @Test
    fun staleInterimForClosedSegmentIsIgnoredButLateFinalCanRevise() {
        val m = DoubaoImeResultMerger()
        m.accept(frame(item("你好。", 0, 0.0, interim = false, vadFinished = true)))
        m.accept(frame(item("世界", 1, 1.5)))
        // 已结束的 0 段的迟到中间结果不能覆盖
        assertEquals("你好。世界", m.accept(frame(item("你好吗", 0, 0.0))))
        // 迟到的 final 修订可以替换该段
        assertEquals("你好！世界", m.accept(frame(item("你好！", 0, 0.0, interim = false, vadFinished = true))))
    }

    @Test
    fun nonstreamResultCountsAsFinal() {
        val m = DoubaoImeResultMerger()
        m.accept(frame(item("开始", 0, 0.0)))
        val out = m.accept(frame(item("开始结束", 0, 0.0, interim = false, nonstream = true)))
        assertEquals("开始结束", out)
    }

    @Test
    fun heartbeatAndVadStartFramesKeepCurrentText() {
        val m = DoubaoImeResultMerger()
        m.accept(frame(item("你好", 0, 0.0)))
        assertEquals("你好", m.accept("""{"extra":{"heartbeat_num":1,"packet_number":3}}"""))
        assertEquals("你好", m.accept("""{"results":[{"text":"x","index":0}],"extra":{"vad_start":true}}"""))
    }

    @Test
    fun legacyWithoutIndexUpdatesSamePart() {
        val m = DoubaoImeResultMerger()
        assertEquals("你好", m.accept("""{"results":[{"text":"你好","start_time":0.0,"is_interim":true}]}"""))
        assertEquals("你好世界", m.accept("""{"results":[{"text":"你好世界","start_time":0.2,"is_interim":true}]}"""))
        assertEquals(
            "你好世界。",
            m.accept("""{"results":[{"text":"你好世界。","start_time":0.2,"is_interim":false,"is_vad_finished":true}]}""")
        )
    }

    @Test
    fun retryPolicyOnlyRetriesCredentialAndRoutingCodes() {
        assertTrue(DoubaoImeApi.isRetryableStatus(40100000L))
        assertTrue(DoubaoImeApi.isRetryableStatus(40100004L))
        assertTrue(DoubaoImeApi.isRetryableStatus(50000104L))
        assertTrue(DoubaoImeApi.isRetryableStatus(50700000L))
        // 配额满 / 成功码不重试
        assertFalse(DoubaoImeApi.isRetryableStatus(40200011L))
        assertFalse(DoubaoImeApi.isRetryableStatus(20000000L))
        assertFalse(DoubaoImeApi.isRetryableStatus(0L))
    }
}
