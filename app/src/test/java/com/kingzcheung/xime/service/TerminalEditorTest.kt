package com.kingzcheung.xime.service

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import com.kingzcheung.xime.settings.SettingsPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.*

class TerminalEditorTest {
    @After fun reset() { TerminalEditor.active = false }

    // Android JVM stubs 不保存 KeyEvent 字段，直接核对真实构造参数。
    private fun sentKeys(block: () -> Unit): List<Pair<Int, Int>> {
        val events = mutableListOf<Pair<Int, Int>>()
        mockConstruction(KeyEvent::class.java) { _, construction ->
            val args = construction.arguments()
            events += (args[0] as Int) to (args[1] as Int)
        }.use { block() }
        return events
    }

    @Test fun `terminal arrows are sent as real key presses even though no text can be read`() {
        // 终端连接：读不到文字、不认选区，只收按键。
        val ic = mock<InputConnection> { on { sendKeyEvent(any()) } doReturn true }
        var steps = 0
        val events = sentKeys { TerminalEditor.sendKeys(ic, KeyEvent.KEYCODE_DPAD_UP, 3) { steps++ } }
        assertEquals(List(3) { listOf(KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_UP to KeyEvent.KEYCODE_DPAD_UP) }.flatten(), events)
        assertEquals(3, steps)
        verify(ic, times(6)).sendKeyEvent(any())
        verify(ic, never()).setSelection(any(), any())
        verify(ic, never()).getTextBeforeCursor(any(), any())
    }

    @Test fun `select and cursor actions in a TYPE_NULL text box work like an ordinary field`() {
        // #772 抖音直播间评论框这类：声明 TYPE_NULL，但读得出文字。
        val textBox = mock<InputConnection> {
            on { getExtractedText(any(), any()) } doReturn android.view.inputmethod.ExtractedText().also { it.text = "你好" }
        }
        // #403：移光标的方向键、行首行尾也按普通输入框做，到头就停；按终端发右键，文末会把焦点移走、键盘收起。
        for (action in listOf("select_all", "select_begin", "select_arrow_left", "select_end", "select_paragraph_start",
            "arrow_left", "arrow_right", "arrow_up", "arrow_down", "home", "end", "line_start", "line_end"))
            assertEquals(action, true, TerminalEditor.editsLikeTextBox(action, android.text.InputType.TYPE_NULL, textBox))
        // 别的动作照旧按终端（粘贴、复制、撤销）。
        for (action in listOf("paste", "copy", "undo"))
            assertEquals(action, false, TerminalEditor.editsLikeTextBox(action, android.text.InputType.TYPE_NULL, textBox))
        assertEquals(true, TerminalEditor.readableTextBox(android.text.InputType.TYPE_NULL, textBox))
        // 真终端（Termux）读不出文字：照旧按终端发方向键，全选不做事。
        val terminal = mock<InputConnection>()
        assertEquals(false, TerminalEditor.editsLikeTextBox("select_all", android.text.InputType.TYPE_NULL, terminal))
        assertEquals(false, TerminalEditor.editsLikeTextBox("arrow_right", android.text.InputType.TYPE_NULL, terminal))
        assertEquals(false, TerminalEditor.readableTextBox(android.text.InputType.TYPE_NULL, terminal))
        // Termius 那种按包名认的终端（visible password 文本框）：不改。
        val termius = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertEquals(false, TerminalEditor.editsLikeTextBox("select_all", termius, textBox))
        assertEquals(false, TerminalEditor.editsLikeTextBox("arrow_right", termius, textBox))
        assertEquals(false, TerminalEditor.readableTextBox(termius, textBox))
    }

    @Test fun `a refused key stops without reporting a step`() {
        val ic = mock<InputConnection> { on { sendKeyEvent(any()) } doReturn false }
        var steps = 0
        sentKeys { TerminalEditor.sendKeys(ic, KeyEvent.KEYCODE_DPAD_LEFT, 5) { steps++ } }
        assertEquals(0, steps)
        verify(ic, times(2)).sendKeyEvent(any())
    }

    @Test fun `editing panel actions map to terminal keys and selection variants move plainly`() {
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, TerminalEditor.keyForEditingAction("arrow_left"))
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, TerminalEditor.keyForEditingAction("select_arrow_right"))
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, TerminalEditor.keyForEditingAction("arrow_up"))
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, TerminalEditor.keyForEditingAction("select_arrow_down"))
        for (start in listOf("home", "line_start", "select_line_start", "select_paragraph_start"))
            assertEquals(start, KeyEvent.KEYCODE_MOVE_HOME, TerminalEditor.keyForEditingAction(start))
        for (end in listOf("end", "line_end", "select_line_end", "select_paragraph_end"))
            assertEquals(end, KeyEvent.KEYCODE_MOVE_END, TerminalEditor.keyForEditingAction(end))
        for (other in listOf("undo", "redo", "copy", "cut", "paste", "select_all", "select_begin", "select_end", "select_reset"))
            assertNull(other, TerminalEditor.keyForEditingAction(other))
    }

    @Test fun `pinyin is shown in the candidate bar inside a terminal without changing the setting`() {
        val context = mock<Context>()
        TerminalEditor.active = true
        assertEquals(SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR, TerminalEditor.inputTextLocation(context))
        verifyNoInteractions(context)
    }
}
