package com.kingzcheung.xime.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import com.kingzcheung.xime.keyboard.RememberedPage
import com.kingzcheung.xime.settings.KeysConfigHelper
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 「记住上次停在的数字/符号页」放回页面的规矩：输入框要数字键盘时照输入框，工具页开着时不叠，返回回到原来的键盘。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeyboardPageRestoreTest {
    private lateinit var vm: KeyboardViewModel

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        vm = KeyboardViewModel(app)
        vm.resetKeyboard(false, "rime_ice")
    }

    @Test fun newFieldOpensOnTheRememberedNumberPage() {
        vm.resetKeyboard(false, "rime_ice", remembered = RememberedPage.NUMBER)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
        vm.exitPanel()
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
    }

    @Test fun numberFieldWinsOverTheRememberedSymbols() {
        vm.resetKeyboard(false, "rime_ice", forceNumberPanel = true, remembered = RememberedPage.SYMBOL)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
        vm.applyPreparedEditorKeyboard(false, "rime_ice", handwriting = false, restarting = false,
            forceNumberPanel = true, remembered = RememberedPage.SYMBOL)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
    }

    /** 进框时已放回符号面板，引擎准备完再走一遍：还是一层符号面板，不叠两层。 */
    @Test fun preparationDoesNotStackTheSymbolPanel() {
        vm.resetKeyboard(false, "rime_ice", remembered = RememberedPage.SYMBOL)
        vm.applyPreparedEditorKeyboard(false, "rime_ice", handwriting = false, restarting = false,
            forceNumberPanel = false, remembered = RememberedPage.SYMBOL)
        val page = vm.page.value as KeyboardPage.Overlay
        assertEquals(OverlayRoute.Symbol, page.route)
        assertEquals(KeyboardPage.Main(MainType.FULL), page.behind)
        vm.closeOverlay()
        assertEquals(KeyboardPage.Main(MainType.FULL), vm.page.value)
    }

    /** 准备时用户已打开别的工具页（OCR）：它照旧在上面，数字页放在它背后，关掉回到数字页。 */
    @Test fun openToolStaysOnTopOfTheRememberedNumberPage() {
        vm.showOverlay(OverlayRoute.Ocr)
        vm.applyPreparedEditorKeyboard(false, "rime_ice", handwriting = false, restarting = false,
            forceNumberPanel = false, remembered = RememberedPage.NUMBER)
        val page = vm.page.value as KeyboardPage.Overlay
        assertEquals(OverlayRoute.Ocr, page.route)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), page.behind)
    }

    @Test fun numberPageFromHandwritingReturnsToHandwriting() {
        vm.applyPreparedEditorKeyboard(false, "handwriting", handwriting = true, restarting = false,
            forceNumberPanel = false, remembered = RememberedPage.NUMBER)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.HANDWRITING), vm.page.value)
    }

    /** 弹出时放回：已经在那页、开着工具页时都不动。 */
    @Test fun restoreOnShowIsIdempotentAndLeavesToolsAlone() {
        vm.restoreRememberedPage(RememberedPage.NUMBER)
        vm.restoreRememberedPage(RememberedPage.NUMBER)
        assertEquals(KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), vm.page.value)
        vm.exitPanel()
        vm.showOverlay(OverlayRoute.Clipboard())
        vm.restoreRememberedPage(RememberedPage.SYMBOL)
        assertEquals(OverlayRoute.Clipboard(), (vm.page.value as KeyboardPage.Overlay).route)
    }
}
