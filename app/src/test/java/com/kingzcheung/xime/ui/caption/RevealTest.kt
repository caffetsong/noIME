package com.kingzcheung.xime.ui.caption

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RevealTest {
    private fun shownAll(text: String) = Reveal().apply { update(text, 0); showAll() }

    @Test fun `new words wait their turn and are written out one by one`() {
        val r = Reveal()
        r.update("今天天气", 1000)
        assertEquals(0, r.shown)
        r.step(1100); r.step(1200)
        r.update("今天天气很好", 1300)
        assertEquals(2, r.shown)
        assertEquals(4, r.backlog)
    }

    @Test fun `punctuation added by the second pass does not hide words already on screen`() {
        val r = shownAll("明天上午我来接你去医院")
        r.update("明天上午我来接你，去医院。", 5000)
        assertEquals(12, r.shown) // up to and including 院
        assertEquals(1, r.backlog) // only 。 still to come
        assertTrue(r.glow(8, 5000) > .9f) // the inserted comma glows
        assertEquals(0f, r.glow(9, 5000)) // 去 is unchanged
    }

    @Test fun `a corrected word stays in place and glows instead of disappearing`() {
        val r = shownAll("我想吃反")
        r.update("我想吃饭了", 2000)
        assertEquals(4, r.shown)
        assertTrue(r.glow(3, 2000) > .9f)
        assertEquals(0f, r.glow(0, 2000))
        assertEquals(1f, r.alpha(3, 2000))
        assertEquals(0f, r.glow(3, 2000 + 1100))
    }

    @Test fun `a fully rewritten short line is replaced where it stood`() {
        val r = shownAll("嗯")
        r.update("恩", 100)
        assertEquals(1, r.shown)
    }

    @Test fun `several characters can come out in one step but never past the end`() {
        val r = Reveal()
        r.update("今天天气", 1000)
        r.step(1100, 3)
        assertEquals(3, r.shown)
        r.step(1200, 3)
        assertEquals(4, r.shown)
        assertEquals(0, r.backlog)
    }

    @Test fun `a tick writes as many characters as fell due in it`() {
        assertEquals(1, charactersPerTick(1000f / 7))
        assertEquals(1, charactersPerTick(33f))
        assertEquals(2, charactersPerTick(1000f / 60))
    }

    @Test fun `settled words are one span and only fading or corrected ones get their own`() {
        val base = Color.White; val accent = Color.Blue
        val r = shownAll("明天上午我来接")
        assertEquals(1, revealedText("明天上午我来接", 7, r, 5000, base, accent).spanStyles.size)
        r.update("明天上午我来接你们", 5000)
        r.step(5000, 2)
        val fading = revealedText("明天上午我来接你们", 9, r, 5090, base, accent)
        assertEquals("明天上午我来接你们", fading.text)
        assertEquals(3, fading.spanStyles.size)
        assertEquals(7, fading.spanStyles.first().end)
        assertEquals(.5f, fading.spanStyles.last().item.color.alpha, .02f)
        // The fade is over: nothing keeps animating and the line is plain again.
        assertEquals(false, r.animating(5200))
        val done = revealedText("明天上午我来接你们", 9, r, 5200, base, accent)
        assertEquals(1, done.spanStyles.size)
        assertEquals(base, done.spanStyles.single().item.color)
    }

    @Test fun `a correction in the middle keeps the words around it in shared spans`() {
        val r = shownAll("我想吃反了")
        r.update("我想吃饭了", 2000)
        val text = revealedText("我想吃饭了", 5, r, 2000, Color.White, Color.Blue)
        assertEquals(listOf(0 to 3, 3 to 4, 4 to 5), text.spanStyles.map { it.start to it.end })
    }
}
