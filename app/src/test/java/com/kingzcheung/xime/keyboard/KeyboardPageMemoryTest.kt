package com.kingzcheung.xime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 「记住上次停在的数字/符号页」的规矩（群友 12-13）：按应用记、只记人自己停的页、收起时记一次。 */
class KeyboardPageMemoryTest {
    private val letters = KeyboardPage.Main(MainType.FULL)
    private val number = KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL)
    private val symbol = KeyboardPage.Overlay(OverlayRoute.Symbol, emptyList(), letters, returnToTextOnClose = true)

    private fun KeyboardPageMemory.hideIn(app: String, page: KeyboardPage, eligible: Boolean = true, on: Boolean = true) {
        enterField(app, eligible)
        shown()
        leave(page, on)
    }

    @Test fun numberPageComesBackInTheSameApp() {
        val memory = KeyboardPageMemory()
        memory.hideIn("wechat", number)
        memory.enterField("wechat", eligible = true)
        assertEquals(RememberedPage.NUMBER, memory.recall(true))
    }

    @Test fun symbolPanelIsRemembered() {
        val memory = KeyboardPageMemory()
        memory.hideIn("qq", symbol)
        memory.enterField("qq", eligible = true)
        assertEquals(RememberedPage.SYMBOL, memory.recall(true))
    }

    @Test fun anotherAppStartsFromItsOwnPage() {
        val memory = KeyboardPageMemory()
        memory.hideIn("wechat", number)
        memory.enterField("browser", eligible = true)
        assertNull(memory.recall(true))
        memory.enterField("wechat", eligible = true)
        assertEquals(RememberedPage.NUMBER, memory.recall(true))
    }

    @Test fun goingBackToLettersForgetsThePage() {
        val memory = KeyboardPageMemory()
        memory.hideIn("wechat", number)
        memory.hideIn("wechat", letters)
        memory.enterField("wechat", eligible = true)
        assertNull(memory.recall(true))
    }

    /** 密码框、数字框这类输入框不记，也不往里放：照输入框自己的要求。 */
    @Test fun fieldsWithTheirOwnKeyboardAreLeftAlone() {
        val memory = KeyboardPageMemory()
        memory.hideIn("bank", number)
        memory.hideIn("bank", letters, eligible = false)
        memory.enterField("bank", eligible = false)
        assertNull(memory.recall(true))
        memory.enterField("bank", eligible = true)
        assertEquals(RememberedPage.NUMBER, memory.recall(true))
    }

    /** 收起按钮先记，后面关符号面板、复位成字母页的回调不能把它冲掉；再弹出后才重新记。 */
    @Test fun onlyTheFirstLeaveOfAShowingCounts() {
        val memory = KeyboardPageMemory()
        memory.enterField("wechat", eligible = true)
        memory.shown()
        memory.leave(symbol, true)
        memory.leave(letters, true)
        assertEquals(RememberedPage.SYMBOL, memory.recall(true))
        memory.shown()
        memory.leave(letters, true)
        assertNull(memory.recall(true))
    }

    @Test fun switchedOffMeansNothingIsKeptOrGiven() {
        val memory = KeyboardPageMemory()
        memory.hideIn("wechat", number, on = false)
        memory.enterField("wechat", eligible = true)
        assertNull(memory.recall(true))
        memory.hideIn("wechat", number)
        memory.enterField("wechat", eligible = true)
        assertNull(memory.recall(false))
    }

    /** 工具页开着时记它背后那层；从符号面板打开的工具页关掉回文字键盘，记字母页。 */
    @Test fun toolPagesRecordWhatTheyCloseTo() {
        val clipboardOverNumber = KeyboardPage.Overlay(OverlayRoute.Clipboard(), emptyList(), number)
        assertEquals(RememberedPage.NUMBER, clipboardOverNumber.rememberedPage())
        val clipboardFromSymbols = KeyboardPage.Overlay(OverlayRoute.Clipboard(), emptyList(), letters, returnToTextOnClose = true)
        assertNull(clipboardFromSymbols.rememberedPage())
        assertNull(KeyboardPage.Main(MainType.HANDWRITING).rememberedPage())
        assertEquals(RememberedPage.COMMON_SYMBOL,
            KeyboardPage.Panel(PanelType.COMMON_SYMBOL, MainType.HANDWRITING).rememberedPage())
    }

    @Test fun oldestAppIsDroppedPastCapacity() {
        val memory = KeyboardPageMemory(capacity = 2)
        memory.hideIn("a", number)
        memory.hideIn("b", number)
        memory.hideIn("c", number)
        memory.enterField("a", eligible = true)
        assertNull(memory.recall(true))
        memory.enterField("c", eligible = true)
        assertEquals(RememberedPage.NUMBER, memory.recall(true))
    }
}
