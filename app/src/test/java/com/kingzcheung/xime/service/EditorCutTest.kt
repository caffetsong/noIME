package com.kingzcheung.xime.service

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.*

/**
 * 他 12-21：Ctrl+X 在很多输入框只复制、原内容被保留。剪切要真的把字拿走：输入框自己的剪切优先，
 * 不接就发真的 Ctrl+X，两样都没剪掉才由键盘复制再用删除键删；任何时候都不能只复制不删、也不能删了没复制。
 */
class EditorCutTest {
    private val clipboard = mutableListOf<String>()
    private var clipboardWorks = true
    private val scheduled = mutableListOf<Runnable>()
    private val logs = mutableListOf<String>()
    private var current = true

    /** 一个假输入框：[menu] 接不接剪切菜单，[ctrlX] 认不认 Ctrl+X，[deleteKey] 认不认删除键，[emptyCommitDeletes] 上屏空串删不删选区。 */
    private inner class Field(var text: String, var start: Int, var end: Int) {
        var menu = true
        var ctrlX = true
        var deleteKey = true
        var emptyCommitDeletes = false
        var ctrlXSent = 0
        var deleteSent = 0
        val selected get() = text.substring(start, end)
        fun cutNow() { clipboard += selected; removeSelection() }
        fun removeSelection() { text = text.removeRange(start, end); end = start }
        val ic: InputConnection = mock {
            on { performContextMenuAction(android.R.id.cut) } doAnswer { if (menu) cutNow(); menu }
            on { getSelectedText(any()) } doAnswer { selected }
            on { getExtractedText(any(), any()) } doAnswer {
                ExtractedText().also { e -> e.text = text; e.startOffset = 0; e.selectionStart = start; e.selectionEnd = end }
            }
            on { commitText(any(), any()) } doAnswer { inv ->
                if ((inv.getArgument<CharSequence>(0)).isEmpty() && emptyCommitDeletes) removeSelection(); true
            }
        }
    }

    private fun cutter(field: Field) = EditorCut(
        writeClipboard = { if (clipboardWorks) { clipboard += it.toString(); true } else false },
        schedule = { _, check -> scheduled += check },
        unschedule = { scheduled -= it },
        sendCtrlX = { field.ctrlXSent++; if (field.ctrlX) field.cutNow() },
        sendDelete = { field.deleteSent++; if (field.deleteKey) field.removeSelection() },
        log = { logs += it },
    )

    private fun runChecks() = scheduled.toList().also { scheduled.clear() }.forEach { it.run() }

    @Test fun `field that cuts by itself is left alone`() {
        val field = Field("你好世界", 2, 4)
        cutter(field).cut(field.ic, password = false) { current }
        runChecks()
        assertEquals("你好", field.text)
        assertEquals(listOf("世界"), clipboard)
        assertEquals(0, field.ctrlXSent)
        assertTrue(logs.isEmpty())
    }

    @Test fun `field that refuses the menu gets a real ctrl x and nothing more`() {
        val field = Field("你好世界", 2, 4).apply { menu = false }
        cutter(field).cut(field.ic, password = false) { current }
        runChecks()
        assertEquals("你好", field.text)
        assertEquals(listOf("世界"), clipboard)
        assertEquals(1, field.ctrlXSent)
        assertEquals(0, field.deleteSent)
    }

    /** 12-21 的样子：不接菜单、不认 Ctrl+X、上屏空串也不删。以前只复制，原文留着。 */
    @Test fun `field that takes neither copies and deletes with the delete key`() {
        val field = Field("你好世界", 2, 4).apply { menu = false; ctrlX = false; emptyCommitDeletes = false }
        cutter(field).cut(field.ic, password = false) { current }
        assertEquals("你好世界", field.text) // 没等核对就不动
        runChecks()
        assertEquals("你好", field.text)
        assertEquals(listOf("世界"), clipboard)
        assertEquals(1, field.deleteSent)
        verify(field.ic, never()).commitText(any(), any())
    }

    @Test fun `text stays when the clipboard cannot be written`() {
        clipboardWorks = false
        val field = Field("你好世界", 2, 4).apply { menu = false; ctrlX = false }
        cutter(field).cut(field.ic, password = false) { current }
        runChecks()
        assertEquals("你好世界", field.text)
        assertEquals(0, field.deleteSent)
    }

    @Test fun `nothing selected does nothing`() {
        val field = Field("你好", 2, 2).apply { menu = false }
        cutter(field).cut(field.ic, password = false) { current }
        runChecks()
        verify(field.ic, never()).performContextMenuAction(any())
        assertEquals(0, field.ctrlXSent)
        assertTrue(clipboard.isEmpty())
    }

    @Test fun `password field is never copied by the keyboard`() {
        val field = Field("secret", 0, 6).apply { menu = false; ctrlX = false }
        cutter(field).cut(field.ic, password = true) { current }
        runChecks()
        assertEquals("secret", field.text)
        assertTrue(clipboard.isEmpty())
        assertEquals(0, field.ctrlXSent)
    }

    @Test fun `switching fields or changing the selection while waiting cancels the fallback`() {
        val field = Field("你好世界", 2, 4).apply { menu = false; ctrlX = false }
        val cut = cutter(field)
        cut.cut(field.ic, password = false) { current }
        current = false
        runChecks()
        assertEquals("你好世界", field.text)
        current = true
        cut.cut(field.ic, password = false) { current }
        field.start = 0; field.end = 1 // 用户另选了一段
        runChecks()
        assertEquals("你好世界", field.text)
        assertTrue(clipboard.isEmpty())
    }

    /** Compose 输入框：不接菜单但自己发了剪切键，读选区时已经剪掉了。 */
    @Test fun `field that already cut while refusing the menu gets no extra keys`() {
        val field = Field("你好世界", 2, 4).apply { menu = false }
        whenever(field.ic.performContextMenuAction(android.R.id.cut)).thenAnswer { field.cutNow(); false }
        cutter(field).cut(field.ic, password = false) { current }
        runChecks()
        assertEquals("你好", field.text)
        assertEquals(listOf("世界"), clipboard)
        assertEquals(0, field.ctrlXSent)
        assertNull(scheduled.firstOrNull())
    }

    @Test fun `a second cut finishes the first check before starting`() {
        val field = Field("你好世界", 2, 4).apply { menu = false; ctrlX = false }
        val cut = cutter(field)
        cut.cut(field.ic, password = false) { current }
        assertEquals(1, scheduled.size)
        cut.cut(field.ic, password = false) { current } // 第一次的核对先跑完：已删掉，第二次没选字
        assertEquals("你好", field.text)
        assertEquals(listOf("世界"), clipboard)
        runChecks()
        assertEquals(1, field.deleteSent)
    }
}
