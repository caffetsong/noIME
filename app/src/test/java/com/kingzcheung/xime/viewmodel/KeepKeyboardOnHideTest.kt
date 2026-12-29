package com.kingzcheung.xime.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 收起再在同一个输入框弹出，键盘原样回来（他 12-14）。收起时会走的复位照真的来一遍：
 * 收起按钮 resetKeyboard、onWindowHidden 的 #334 复位、clearInputState 关覆盖页 + 新输入会话。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeepKeyboardOnHideTest {
    private lateinit var vm: KeyboardViewModel
    private var session = 100L

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        vm = KeyboardViewModel(app)
        vm.resetKeyboard(false, "rime_ice")
    }

    /** 收起：先记，再把收起时那几步复位都做一遍。 */
    private fun hide(ascii: Boolean): HiddenKeyboard {
        val kept = vm.hiddenKeyboard()
        while (vm.page.value is KeyboardPage.Overlay) vm.closeOverlay()
        vm.synchronizeInputSession(++session, 0, ascii, "rime_ice")
        vm.resetKeyboard(ascii, "rime_ice")
        return kept
    }

    @Test fun numberPageComesBack() {
        vm.enterPanel(PanelType.NUMBER)
        val kept = hide(ascii = false)
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
        vm.exitPanel()
        assertEquals(KeyboardLayoutState.Chinese, vm.keyboardState.value)
    }

    /** 收起超过一分钟、开关关着（#1233）：回字母页，没关掉的常用符号页也回来；大写锁定照旧放回。 */
    @Test fun expiredPageStaysOnLettersButKeepsCapsLock() {
        vm.resetKeyboard(true, "rime_ice")
        vm.doubleTapShift()
        vm.enterPanel(PanelType.NUMBER)
        val kept = hide(ascii = true)
        vm.restoreHiddenKeyboard(kept, page = false)
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
        assertEquals(ShiftMode.CAPS, vm.shiftMode.value)

        vm.resetKeyboard(false, "rime_ice")
        vm.enterPanel(PanelType.COMMON_SYMBOL)
        val symbols = vm.hiddenKeyboard()
        vm.restoreHiddenKeyboard(symbols, page = false)
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
    }

    @Test fun englishCapsLockStaysLocked() {
        vm.resetKeyboard(true, "rime_ice")
        vm.doubleTapShift()
        assertEquals(ShiftMode.CAPS, vm.shiftMode.value)
        val kept = hide(ascii = true)
        assertEquals(ShiftMode.OFF, vm.shiftMode.value)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(ShiftMode.CAPS, vm.shiftMode.value)
        assertEquals(KeyboardLayoutState.English, vm.keyboardState.value)
    }

    /** 英文数字页上锁着大写：回来还是数字页，按 abc 回英文时还锁着。 */
    @Test fun capsLockUnderTheNumberPage() {
        vm.resetKeyboard(true, "rime_ice")
        vm.doubleTapShift()
        vm.enterPanel(PanelType.NUMBER)
        val kept = hide(ascii = true)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
        vm.exitPanel()
        assertEquals(KeyboardLayoutState.English, vm.keyboardState.value)
        assertEquals(ShiftMode.CAPS, vm.shiftMode.value)
    }

    @Test fun symbolPanelComesBack() {
        vm.showOverlay(OverlayRoute.Symbol)
        val kept = hide(ascii = false)
        vm.restoreHiddenKeyboard(kept)
        val page = vm.page.value as KeyboardPage.Overlay
        assertEquals(OverlayRoute.Symbol, page.route)
        vm.closeOverlay()
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
    }

    /** 数字框里自己切回了字母：收起再弹出还是字母，不被输入框的数字键盘盖掉。 */
    @Test fun lettersChosenInANumberFieldStay() {
        vm.resetKeyboard(false, "rime_ice", forceNumberPanel = true)
        vm.exitPanel()
        val kept = vm.hiddenKeyboard()
        vm.resetKeyboard(false, "rime_ice", forceNumberPanel = true)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
    }

    /** 弹出时已经换成中文键盘（「打开键盘时退出英文」等）：不把英文的大写锁定带过去。 */
    @Test fun capsLockNotCarriedToAnotherKeyboard() {
        vm.resetKeyboard(true, "rime_ice")
        vm.doubleTapShift()
        val kept = hide(ascii = false)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(ShiftMode.OFF, vm.shiftMode.value)
        vm.resetKeyboard(true, "rime_ice")
        vm.restoreHiddenKeyboard(kept, capsLock = false)
        assertEquals(ShiftMode.OFF, vm.shiftMode.value)
    }

    /** 准备时用户已打开 OCR：不动它；大写锁定照放。 */
    @Test fun openToolIsLeftAlone() {
        vm.resetKeyboard(true, "rime_ice")
        vm.doubleTapShift()
        vm.enterPanel(PanelType.NUMBER)
        val kept = hide(ascii = true)
        vm.showOverlay(OverlayRoute.Ocr)
        vm.restoreHiddenKeyboard(kept)
        assertEquals(OverlayRoute.Ocr, (vm.page.value as KeyboardPage.Overlay).route)
        assertEquals(ShiftMode.CAPS, vm.shiftMode.value)
    }

    /** 已经是收起时的样子（数字框弹出就是数字页）：不重进一遍。 */
    @Test fun nothingToDoWhenAlreadyThere() {
        vm.resetKeyboard(false, "rime_ice", forceNumberPanel = true)
        val kept = vm.hiddenKeyboard()
        vm.resetKeyboard(false, "rime_ice", forceNumberPanel = true)
        vm.restoreHiddenKeyboard(kept)
        assertTrue(vm.page.value == KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL))
        vm.exitPanel()
        assertEquals(KeyboardLayoutState.Chinese, vm.keyboardState.value)
    }
}
