package com.kingzcheung.xime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 收起再在同一个输入框弹出，键盘原样回来（他 12-14）：只认同一个框、只记第一下、只放回一次。 */
class KeepStateOnHideTest {
    private val chat = Triple("com.tencent.mm", 7, 1)
    private val search = Triple("com.tencent.mm", 9, 1)
    private val keep = KeepStateOnHide<Triple<String, Int, Int>, String>()

    @Test fun sameFieldGetsTheStateBack() {
        keep.hide(chat) { "number" }
        assertEquals("number", keep.shown(chat, session = 1, preparationPending = false))
        // 用掉了：之后宿主又重开、再弹出都不会拿旧状态盖回去。
        assertNull(keep.shown(chat, session = 1, preparationPending = false))
    }

    /** 收起按钮先记，后面 onFinishInputView / onWindowHidden（键盘已被复位成字母页）不能冲掉。 */
    @Test fun onlyTheFirstHideCallbackRecords() {
        keep.hide(chat) { "number" }
        keep.hide(chat) { "letters-after-reset" }
        keep.hide(chat) { "letters-after-reset" }
        assertEquals("number", keep.shown(chat, 1, false))
    }

    @Test fun otherFieldDropsTheState() {
        keep.hide(chat) { "number" }
        keep.fieldStarted(search)
        assertNull(keep.shown(search, 1, false))
        keep.hide(chat) { "number" }
        assertNull(keep.shown(search, 2, false))
    }

    /** 收着时宿主重开了同一个框（不是 restarting 的新连接）：还是同一个框，照样放回。 */
    @Test fun sameFieldRestartedWhileHiddenKeepsTheState() {
        keep.hide(chat) { "caps" }
        keep.fieldStarted(chat)
        assertEquals("caps", keep.shown(chat, 3, preparationPending = true))
    }

    /** 弹出后还有引擎准备：准备复位完再放一次，只认这次弹出的会话，放完用掉。 */
    @Test fun preparationOfTheSameShowGetsItOnce() {
        keep.hide(chat) { "number" }
        assertEquals("number", keep.shown(chat, 5, preparationPending = true))
        assertNull(keep.prepared(4))
        assertEquals("number", keep.prepared(5))
        assertNull(keep.prepared(5))
    }

    /** 准备还没做完宿主又重开了输入框（新会话、再一次 onStartInputView）：旧状态作废。 */
    @Test fun restartBeforePreparationDropsTheState() {
        keep.hide(chat) { "number" }
        keep.shown(chat, 5, preparationPending = true)
        assertNull(keep.shown(chat, 6, preparationPending = true))
        assertNull(keep.prepared(6))
    }

    /** 一分钟内是临时收起，停的页原样回来；再久看开关（#1233）。准备完再放的那次和弹出时一个判断。 */
    @Test fun pageExpiresAfterAMinute() {
        var now = 1_000L
        val timed = KeepStateOnHide<Triple<String, Int, Int>, String> { now }
        timed.hide(chat) { "number" }
        now += KeepStateOnHide.KEEP_PAGE_MS
        assertEquals("number", timed.shown(chat, 1, false))
        assertEquals(false, timed.pageExpired)
        timed.hide(chat) { "number" }
        now += KeepStateOnHide.KEEP_PAGE_MS + 1
        assertEquals("number", timed.shown(chat, 2, preparationPending = true))
        assertEquals(true, timed.pageExpired)
        now += 5_000
        assertEquals("number", timed.prepared(2))
        assertEquals(true, timed.pageExpired)
        timed.hide(chat) { "number" }
        now += 10
        timed.shown(chat, 3, false)
        assertEquals(false, timed.pageExpired)
    }

    @Test fun nextHideRecordsAgain() {
        keep.hide(chat) { "number" }
        keep.shown(chat, 1, false)
        keep.hide(chat) { "symbol" }
        assertEquals("symbol", keep.shown(chat, 2, false))
    }

    /** 设置里的试打框（身份为 null）不记；也不留上一个框的。 */
    @Test fun unownedFieldRecordsNothing() {
        keep.hide(chat) { "number" }
        keep.shown(chat, 1, false)
        keep.hide(null) { "number" }
        assertNull(keep.shown(chat, 2, false))
    }

    @Test fun hiddenPageSplitsSymbolPanelAndClosesTools() {
        val number = KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL)
        val letters = KeyboardPage.Main(MainType.FULL)
        assertEquals(HiddenPage(number, false), number.hiddenPage())
        assertEquals(HiddenPage(letters, true), KeyboardPage.Overlay(OverlayRoute.Symbol, emptyList(), letters, true).hiddenPage())
        // 数字页上开着剪贴板：剪贴板收起时关掉，回到数字页。
        assertEquals(HiddenPage(number, false), KeyboardPage.Overlay(OverlayRoute.Emoji, emptyList(), number).hiddenPage())
        // 从符号面板打开的表情：关掉回文字键盘。
        val handwritingNumber = KeyboardPage.Panel(PanelType.NUMBER, MainType.HANDWRITING)
        assertEquals(HiddenPage(KeyboardPage.Main(MainType.HANDWRITING), false),
            KeyboardPage.Overlay(OverlayRoute.Emoji, emptyList(), handwritingNumber, returnToTextOnClose = true).hiddenPage())
    }
}
