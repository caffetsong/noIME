package com.kingzcheung.xime.ui.keyboard

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 引擎起不来时的基础键盘：26 个字母、10 个数字、空格、删除、回车都在，且都不经过引擎（12-13 P0 排查 R02）。 */
class BasicFallbackLayoutTest {
    private fun texts(rows: List<List<BasicFallbackKey>>) = rows.flatten().mapNotNull { it.text }.toSet()
    private fun codes(rows: List<List<BasicFallbackKey>>) = rows.flatten().mapNotNull { it.keyCode }.toSet()

    @Test
    fun `字母页有全部小写和大写字母、空格、删除、回车`() {
        val lower = BasicFallbackLayout.letters(upper = false)
        val upper = BasicFallbackLayout.letters(upper = true)
        assertTrue(texts(lower).containsAll(('a'..'z').map(Char::toString)))
        assertTrue(texts(upper).containsAll(('A'..'Z').map(Char::toString)))
        for (rows in listOf(lower, upper)) {
            assertTrue(" " in texts(rows))
            assertEquals(setOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER), codes(rows))
            assertTrue(rows.flatten().any { it.toggle == BasicFallbackToggle.SYMBOLS })
        }
    }

    @Test
    fun `符号页有全部数字、删除、回车，能切回字母`() {
        val rows = BasicFallbackLayout.symbols
        assertTrue(texts(rows).containsAll(('0'..'9').map(Char::toString)))
        assertEquals(setOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER), codes(rows))
        assertTrue(rows.flatten().any { it.toggle == BasicFallbackToggle.LETTERS })
    }

    @Test
    fun `每个键要么上屏要么发键要么切页，不会有点了没反应的键`() {
        for (rows in listOf(BasicFallbackLayout.letters(false), BasicFallbackLayout.letters(true), BasicFallbackLayout.symbols)) {
            rows.flatten().forEach { key ->
                assertEquals(key.label, 1, listOfNotNull(key.text, key.keyCode, key.toggle).size)
                assertTrue(key.weight > 0f)
            }
            assertEquals(4, rows.size)
        }
    }
}
