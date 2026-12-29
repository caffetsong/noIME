package com.kingzcheung.xime.speech.caption

import com.kingzcheung.xime.speech.ThirdPassGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CaptionCorrectorTest {
    private val audio = FloatArray(16_000)

    @Test
    fun `a better reading replaces the caption once and keeps draft digits`() {
        val out = Collections.synchronizedList(ArrayList<String>())
        val c = CaptionCorrector(open = { CaptionCorrector.Recognizer { "它的长下颚上布满了七十多颗牙齿" } }, gate = ThirdPassGate(), clock = { 0L })
        c.submit(audio, "他的床下颚上铺满了70多颗牙齿", 0L) { out += it }
        c.shutdown(clear = false, waitMs = 5_000L)
        assertEquals(listOf("它的长下颚上布满了70多颗牙齿"), out)
    }

    @Test
    fun `same text or a rejected reading changes nothing`() {
        val out = Collections.synchronizedList(ArrayList<String>())
        val readings = ArrayDeque(listOf("今天开会", "", "好的好的好的好的好的好的"))
        val c = CaptionCorrector(open = { CaptionCorrector.Recognizer { readings.removeFirst() } }, gate = ThirdPassGate(), clock = { 0L })
        c.submit(audio, "今天开会", 0L) { out += it }
        c.submit(audio, "明天见", 0L) { out += it }
        c.shutdown(clear = false, waitMs = 5_000L)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `a sentence that waited past the limit is skipped`() {
        val decoded = AtomicInteger()
        val c = CaptionCorrector(open = { CaptionCorrector.Recognizer { decoded.incrementAndGet(); "别的字" } }, gate = ThirdPassGate(),
            maxLagMs = 15_000L, clock = { 20_000L })
        c.submit(audio, "原来的字", 0L) { }
        c.shutdown(clear = false, waitMs = 5_000L)
        assertEquals(0, decoded.get())
        assertEquals(1, c.skipped)
    }

    @Test
    fun `when the model falls behind only the newest waiting sentence is kept`() {
        val gate = CountDownLatch(1)
        val seen = Collections.synchronizedList(ArrayList<String>())
        val c = CaptionCorrector(open = {
            CaptionCorrector.Recognizer { samples -> gate.await(5, TimeUnit.SECONDS); "第${samples.size}句" }
        }, gate = ThirdPassGate(), clock = { 0L })
        c.submit(FloatArray(1), "一", 0L) { seen += it }
        Thread.sleep(200) // 第一句已在算
        c.submit(FloatArray(2), "二", 0L) { seen += it }
        c.submit(FloatArray(3), "三", 0L) { seen += it }
        gate.countDown()
        c.shutdown(clear = false, waitMs = 5_000L)
        assertEquals(listOf("第1句", "第3句"), seen)
        assertEquals(1, c.skipped)
    }

    @Test
    fun `a model that fails to open turns correction off without throwing`() {
        val opens = AtomicInteger()
        val c = CaptionCorrector(open = { opens.incrementAndGet(); error("no model") }, gate = ThirdPassGate(), clock = { 0L })
        c.submit(audio, "一句", 0L) { }
        c.submit(audio, "两句", 0L) { }
        c.shutdown(clear = false, waitMs = 5_000L)
        assertEquals(1, opens.get())
    }

    @Test
    fun `a closed caption line takes one correction only`() {
        val t = CaptionTranscript()
        t.update(1L, "初稿", 0L, 1_000L, 0, true, "")
        assertFalse(t.correct(2L, "没有这句"))
        assertTrue(t.correct(1L, "校正后"))
        assertEquals("校正后", t[1L]!!.text)
        assertFalse(t.correct(1L, "再改一次"))
        assertEquals("校正后", t[1L]!!.text)
        // 还没定稿的句子不校正
        t.update(3L, "说着", 0L, 0L, 0, false, "")
        assertFalse(t.correct(3L, "改"))
    }
}
