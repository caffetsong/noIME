package com.kingzcheung.xime.service

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

/** 他 12-17：Claude 发完消息把输入框临时换成 TYPE_NULL，接着打的首字母原样进了框（「r案后」）。 */
class NullEditorKeyHoldTest {
    private val claude = "com.anthropic.claude"
    private val hold = NullEditorKeyHold<String>(windowMs = 2_000)

    private fun text(pkg: String = claude, now: Long) = hold.editorStarted(pkg, textEditor = true, nullEditor = false, excluded = false, now = now)
    private fun none(pkg: String = claude, now: Long, excluded: Boolean = false) =
        hold.editorStarted(pkg, textEditor = false, nullEditor = true, excluded = excluded, now = now)
    private fun down(name: String, code: Int, now: Long, typing: Boolean = true) = hold.hold(name, code, true, typing, now)
    private fun up(name: String, code: Int, now: Long) = hold.hold(name, code, false, true, now)

    @Test fun `keys typed while the sent message box is TYPE_NULL are replayed into the box that comes back`() {
        assertEquals(NullEditorKeyHold.Resolution.None, text(now = 0))
        assertEquals(NullEditorKeyHold.Resolution.None, none(now = 100))
        assertTrue(down("r↓", KeyEvent.KEYCODE_R, 300))
        assertTrue(up("r↑", KeyEvent.KEYCODE_R, 350))
        assertTrue(down("a↓", KeyEvent.KEYCODE_A, 400))
        val back = text(now = 1_700)
        assertEquals(NullEditorKeyHold.Resolution.Replay(listOf("r↓", "r↑", "a↓")), back)
        // 回放过了：后面的键（包括 a 的抬起）照常走，不再存。
        assertFalse(up("a↑", KeyEvent.KEYCODE_A, 1_750))
        assertFalse(down("n↓", KeyEvent.KEYCODE_N, 1_800))
    }

    @Test fun `without the text to TYPE_NULL jump nothing is held`() {
        // 本来就是 TYPE_NULL 的页面（列表页按快捷键）：直通。
        none(now = 0)
        assertFalse(down("j↓", KeyEvent.KEYCODE_J, 100))
        // 另一个应用的文字框之后进的 TYPE_NULL：也直通。
        text(pkg = "md.obsidian", now = 200)
        none(now = 300)
        assertFalse(down("j↓", KeyEvent.KEYCODE_J, 400))
    }

    @Test fun `terminals and games are excluded`() {
        hold.editorStarted(claude, textEditor = true, nullEditor = false, excluded = true, now = 0)
        none(now = 100)
        assertFalse(down("a↓", KeyEvent.KEYCODE_A, 200))
        text(now = 300)
        none(now = 400, excluded = true)
        assertFalse(down("a↓", KeyEvent.KEYCODE_A, 500))
    }

    @Test fun `shortcuts and non-typing keys still go straight to the app`() {
        text(now = 0); none(now = 10)
        assertFalse(down("esc↓", KeyEvent.KEYCODE_ESCAPE, 20, typing = false))
        assertFalse(up("esc↑", KeyEvent.KEYCODE_ESCAPE, 30))
        assertTrue(down("b↓", KeyEvent.KEYCODE_B, 40))
    }

    @Test fun `when the box does not come back in time the keys are sent to the app as before`() {
        text(now = 0); none(now = 100)
        assertTrue(down("x↓", KeyEvent.KEYCODE_X, 200))
        assertTrue(up("x↑", KeyEvent.KEYCODE_X, 250))
        assertEquals(emptyList<String>(), hold.expire(2_099))
        assertEquals(listOf("x↓", "x↑"), hold.expire(2_100))
        // 窗口过了：不再存，文字框回来也没有可回放的。
        assertFalse(down("y↓", KeyEvent.KEYCODE_Y, 2_200))
        assertEquals(NullEditorKeyHold.Resolution.None, text(now = 2_300))
    }

    @Test fun `a second TYPE_NULL restart keeps holding without extending the window`() {
        text(now = 0); none(now = 0)
        assertTrue(down("a↓", KeyEvent.KEYCODE_A, 500))
        assertEquals(NullEditorKeyHold.Resolution.None, none(now = 1_000))
        assertEquals(2_000L, hold.deadline)
        assertEquals(NullEditorKeyHold.Resolution.Replay(listOf("a↓")), text(now = 1_500))
    }

    @Test fun `another app taking focus drops keys that were not meant for it`() {
        text(now = 0); none(now = 0)
        assertTrue(down("a↓", KeyEvent.KEYCODE_A, 100))
        assertEquals(NullEditorKeyHold.Resolution.Drop(listOf("a↓")), text(pkg = "md.obsidian", now = 500))
    }

    @Test fun `typing keys are letters digits punctuation space and backspace without modifiers`() {
        for (code in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_SLASH))
            assertTrue(code.toString(), isHeldTypingKey(code, ctrl = false, alt = false, meta = false))
        assertFalse(isHeldTypingKey(KeyEvent.KEYCODE_V, ctrl = true, alt = false, meta = false))
        assertFalse(isHeldTypingKey(KeyEvent.KEYCODE_ENTER, ctrl = false, alt = false, meta = false))
        assertFalse(isHeldTypingKey(KeyEvent.KEYCODE_TAB, ctrl = false, alt = false, meta = false))
        assertFalse(isHeldTypingKey(KeyEvent.KEYCODE_ESCAPE, ctrl = false, alt = false, meta = false))
    }
}
