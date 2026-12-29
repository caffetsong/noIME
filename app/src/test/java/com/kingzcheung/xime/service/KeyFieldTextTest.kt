package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 应用那边：commitText 当场写进去，按键排到这一轮的最后才处理（ViewRootImpl 的消息队列）。 */
class KeyFieldTextTest {
    private fun typed(text: String, numberField: Boolean = false): Pair<String, Int> {
        val field = StringBuilder()
        val queued = StringBuilder()
        KeyFieldText.type(text, numberField,
            key = { if (it in '0'..'9') queued.append(it) else field.append(it) }, // InputMethodService.sendKeyChar
            period = { queued.append('.') }, whole = { field.append(it) })
        return field.append(queued).toString() to queued.length
    }

    @Test fun `letters after digits stay after them`() {
        for (text in listOf("aaa123bbb", "1a2b3c", "0571-8888", "138 0013 8000", "a1.b2", "Pa55word!", "1.5", "abc", "abc123", "123"))
            assertEquals(text, typed(text).first)
        for (text in listOf("3.14", "-3.5", "1,234.5", "12-5")) assertEquals(text, typed(text, numberField = true).first)
    }

    @Test fun `digits still arrive as key events where the field may accept nothing else`() {
        assertEquals("123456" to 6, typed("123456"))
        assertEquals("3.14" to 4, typed("3.14", numberField = true))
        assertEquals("+8613800138000" to 13, typed("+8613800138000"))
        assertTrue(KeyFieldText.allKeys("123456", false) && !KeyFieldText.allKeys("0571-8888", false))
    }
}
