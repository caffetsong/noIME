package com.kingzcheung.xime.service

import android.app.Application
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.settings.SettingsPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #732：投屏、远程桌面的输入框收到字就转给对面，自己不留，光标前后永远是空串。以前当成「到头了」，方向键一个也不发。
 * 用系统自己的 BaseInputConnection（不带编辑器）来试，不是照着猜的假连接。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], application = Application::class)
class EmptyShellCursorTest {
    private open class Host(editor: Boolean) : BaseInputConnection(View(ApplicationProvider.getApplicationContext()), editor) {
        val arrows = mutableListOf<Int>()
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)
                arrows += event.keyCode
            return true
        }
    }

    private val left = KeyEvent.KEYCODE_DPAD_LEFT
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT
    private val up = KeyEvent.KEYCODE_DPAD_UP
    private val down = KeyEvent.KEYCODE_DPAD_DOWN

    private fun shell() = Host(editor = false).let { it to TrackedInputConnection(it) }

    @Test fun `after typing into a mirrored app every way of moving the caret sends the arrow keys`() {
        val (host, ic) = shell()
        ic.commitText("你好", 1)
        assertEquals("", ic.getTextBeforeCursor(1, 0).toString())
        val cursor = EditorCursor()
        cursor.observeSelection(ic, 0, 0) // 宿主给的初始选区多半是 0
        var steps = 0
        cursor.moveWithFeedback(ic, -2) { steps++ }
        assertEquals(2, steps)
        assertTrue(cursor.move(ic, 1))
        assertTrue(cursor.movePhysical(ic, left))
        assertTrue(cursor.movePhysical(ic, up))
        assertTrue(cursor.movePhysical(ic, down, multiLine = true))
        assertTrue(cursor.moveLine(ic, -1))
        assertTrue(cursor.moveLine(ic, 1, multiLine = true))
        assertEquals(listOf(left, left, right, left, up, down, up, down), host.arrows)
    }

    @Test fun `letters shown in the field while composing do not hide that the host keeps nothing`() {
        val (host, ic) = shell()
        ic.setComposingText("ni'hao", 1)
        ic.getTextBeforeCursor(16, 0)
        ic.commitText("你好", 1)
        assertTrue(EditorCursor().move(ic, -1))
        assertEquals(listOf(left), host.arrows)
    }

    @Test fun `nothing typed yet is not proof so an empty box still never gets an arrow`() {
        for (editor in listOf(false, true)) {
            val host = Host(editor)
            val ic = TrackedInputConnection(host)
            assertFalse(EditorCursor().move(ic, 1))
            assertFalse(EditorCursor().moveLine(ic, 1))
            assertEquals(emptyList<Int>(), host.arrows)
        }
    }

    /** 自己存字、只是不给 ExtractedText 的框：打过字、又被应用清空（点发送），到头照旧停（#403）。 */
    @Test fun `a field that kept the text once is never treated as a shell even after it is emptied`() {
        val told = Host(editor = true)
        val byReport = TrackedInputConnection(told)
        byReport.commitText("你好", 1)
        byReport.keepsNoText.selectionReported(2, 2)
        told.editable!!.clear()
        assertFalse(EditorCursor().move(byReport, 1))

        val read = Host(editor = true)
        val byReading = TrackedInputConnection(read)
        byReading.commitText("你好", 1)
        assertEquals("你好", byReading.getTextBeforeCursor(16, 0).toString())
        read.editable!!.clear()
        assertFalse(EditorCursor().move(byReading, 1))
        assertEquals(emptyList<Int>(), told.arrows + read.arrows)
    }

    @Test fun `a text box that answers with its text is never a shell`() {
        val host = object : Host(editor = true) {
            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int) = ExtractedText().apply {
                text = editable.toString()
                selectionStart = android.text.Selection.getSelectionStart(editable)
                selectionEnd = android.text.Selection.getSelectionEnd(editable)
            }
        }
        val ic = TrackedInputConnection(host)
        ic.commitText("好", 1)
        host.editable!!.clear()
        assertFalse(EditorCursor().move(ic, 1))
        assertFalse(EditorCursor().move(ic, -1))
        assertEquals(emptyList<Int>(), host.arrows)
    }

    @After fun reset() { TerminalEditor.remoteScreen = false }

    private val plain = InputType.TYPE_CLASS_TEXT
    private val multi = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    private fun remote(app: String, type: Int) = EditorInfoClassifier.isRemoteScreenEditor(
        EditorInfo().apply { packageName = app; inputType = type })

    /** RustDesk 的画面输入框预先填满「1」：能读能设光标，可只有方向键会转给对面。 */
    @Test fun `RustDesk screen gets arrow keys and never a caret move inside its filler`() {
        val selections = mutableListOf<Int>()
        val host = object : Host(editor = true) {
            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int) = ExtractedText().apply {
                text = editable.toString()
                selectionStart = android.text.Selection.getSelectionStart(editable)
                selectionEnd = android.text.Selection.getSelectionEnd(editable)
            }
            override fun setSelection(start: Int, end: Int): Boolean { selections += start; return super.setSelection(start, end) }
        }
        host.commitText("1".repeat(1024), 1)
        TerminalEditor.remoteScreen = remote("com.carriez.flutter_hbb", multi)
        val ic = TrackedInputConnection(host)
        val cursor = EditorCursor()
        cursor.observeSelection(ic, 1024, 1024)
        var steps = 0
        cursor.moveWithFeedback(ic, -2) { steps++ }
        assertEquals(2, steps)
        assertTrue(cursor.movePhysical(ic, right))
        assertTrue(cursor.moveLine(ic, -1, multiLine = true))
        assertTrue(cursor.movePhysical(ic, down, multiLine = true))
        assertEquals(listOf(left, left, right, up, down), host.arrows)
        assertEquals(emptyList<Int>(), selections)
    }

    @Test fun `codes stay out of the RustDesk screen while its chat and ID boxes and other apps are ordinary`() {
        val rustDesk = "com.carriez.flutter_hbb"
        assertTrue(remote(rustDesk, multi))
        assertFalse(remote(rustDesk, multi or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT))
        assertFalse(remote(rustDesk, plain))
        assertFalse(remote("com.tencent.mm", multi))
        val inBox = SettingsPreferences.INPUT_TEXT_INPUT_BOX
        assertEquals(inBox, TerminalEditor.inputTextLocation { inBox })
        TerminalEditor.remoteScreen = true
        assertEquals(SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR, TerminalEditor.inputTextLocation { inBox })
    }
}
