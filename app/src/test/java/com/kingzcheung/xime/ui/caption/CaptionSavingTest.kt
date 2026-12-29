package com.kingzcheung.xime.ui.caption

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionSavingTest {
    @Test fun `a line calling any of the holder's names buzzes, other lines do not`() {
        val names = "老王 王叔，爷爷"
        assertTrue(callsName("老王，过来吃饭了", names))
        assertTrue(callsName("爷爷你看这个", names))
        assertTrue(callsName("王叔在家吗？", names))
        assertFalse(callsName("今天天气不错", names))
        assertFalse(callsName("今天天气不错", " ,，"))
        assertTrue(callsName("Hi Tom, are you there", "tom"))
    }

    @Test fun `a transcript line is speaker, clock and words`() {
        val line = transcriptLine(null, 0L, "你好")
        assertTrue(line.startsWith("说话的人  ") && line.endsWith("  你好"))
    }

    @Test fun `without speakers only the words are copied, in paragraphs like the screen`() {
        val t = TranscriptBuilder()
        t.add(null, 0L, 1_000L, "今天开会。")
        t.add(null, 2_000L, 3_000L, "先说预算。")
        // A pause longer than the screen's paragraph gap starts a new line.
        t.add(null, 3_000L + PARAGRAPH_GAP_MS, 9_000L, "下一个话题。")
        t.addReply("我（写）", "好的")
        t.add(null, 10_000L, 11_000L, "继续。")
        org.junit.Assert.assertEquals("今天开会。先说预算。\n下一个话题。\n我（写）：好的\n继续。\n", t.toString())
        assertFalse(t.toString().contains("说话的人"))
    }

    @Test fun `told-apart speakers keep name and time, and a copy continues where it stopped`() {
        val t = TranscriptBuilder()
        t.add("第 1 个人", 0L, 1_000L, "你好")
        t.add(null, 1_500L, 2_000L, "嗯")
        val more = t.copy()
        more.add(null, 2_500L, 3_000L, "对")
        val lines = more.toString().lines()
        assertTrue(lines[0].startsWith("第 1 个人  ") && lines[0].endsWith("  你好"))
        org.junit.Assert.assertEquals("嗯对", lines[1])
        org.junit.Assert.assertEquals("", TranscriptBuilder().toString())
        // The copy does not change the original.
        org.junit.Assert.assertEquals(2, t.toString().lines().filter { it.isNotEmpty() }.size)
        assertTrue(t.toString().endsWith("嗯\n"))
    }

    @Test fun `records are kept three days`() {
        org.junit.Assert.assertEquals(259_200_000L, CaptionAutoSave.KEEP_MS)
    }
}
