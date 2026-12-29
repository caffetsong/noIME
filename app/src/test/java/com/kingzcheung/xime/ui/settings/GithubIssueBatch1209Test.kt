package com.kingzcheung.xime.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.clipboard.ClipboardGroupStore
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.rime.RimeEngine
import com.kingzcheung.xime.service.SIMPLIFIED_DICTIONARY_SCHEMES
import com.kingzcheung.xime.settings.FourteenKeySymbols
import com.kingzcheung.xime.settings.InputScheme
import com.kingzcheung.xime.settings.QwertySwipeSymbols
import com.kingzcheung.xime.ui.keyboard.KeyButton
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SwipeableKeyButton
import com.kingzcheung.xime.ui.menubar.ClipboardView
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h900dp-xhdpi")
class GithubIssueBatch1209Test {
    @Before fun resetClipboardBefore() = com.kingzcheung.xime.clipboard.ClipboardTestReset.reset()
    @After fun resetClipboardAfter() = com.kingzcheung.xime.clipboard.ClipboardTestReset.reset()

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun symbolBoardWeightsStayStrictlyPositiveAcrossAllLayoutsAndEdgeInputs() {
        // #873/#876/#921: 任何行宽组合、空键或浮点残差都不能向 RowScope.weight 传入 <= 0 或 NaN。
        for (evenMerged in listOf(false, true)) {
            val qwertyRows = QwertySwipeSymbols.rows.map { r -> r.map(Char::toString) }
            val qwertyMax = qwertyRows.maxOf { r -> r.map { symbolBoardKeyWeight(it, false, evenMerged) }.sum() }
            assertEquals(10f, qwertyMax, 1e-4f)
            assertEquals(0f, symbolBoardRowPadWeight(10f, qwertyMax), 0f)
            assertEquals(0.5f, symbolBoardRowPadWeight(9f, qwertyMax), 1e-4f)
            assertEquals(1.5f, symbolBoardRowPadWeight(7f, qwertyMax), 1e-4f)

            for (row in FourteenKeySymbols.rows) {
                for (k in row) {
                    val w = symbolBoardKeyWeight(k, custom = true, evenMerged = evenMerged)
                    assertTrue("weight must be > 0 for $k: $w", w.isFinite() && w > 0f)
                }
            }
        }
        assertEquals(1f, symbolBoardKeyWeight("", custom = true, evenMerged = false), 0f)
        assertEquals(0f, symbolBoardRowPadWeight(10f - 5e-4f, 10f), 0f)
        assertEquals(0f, symbolBoardRowPadWeight(10.5f, 10f), 0f)
        assertEquals(0f, symbolBoardRowPadWeight(Float.NaN, 10f), 0f)
        assertEquals(0f, symbolBoardRowPadWeight(9f, Float.NaN), 0f)
    }

    @Test fun t9DigitBadgesRespectSwipeUpHintsSwitch() {
        // #830/#927: 关掉「上方角标提示」后，九键 1～9 的数字角标隐藏；打开时正常显示。
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(rule.activity)
        var showUpHints by mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(swipeUpHints = showUpHints)
                ) {
                    Row(Modifier.requiredSize(240.dp, 64.dp)) {
                        KeyButton(
                            text = "ABC",
                            onClick = {},
                            backgroundColor = Color.DarkGray,
                            textColor = Color.White,
                            modifier = Modifier.weight(1f),
                            badgeText = "2",
                        )
                        SwipeableKeyButton(
                            text = "DEF",
                            onClick = {},
                            backgroundColor = Color.DarkGray,
                            textColor = Color.White,
                            modifier = Modifier.weight(1f),
                            badgeText = "3",
                        )
                    }
                }
            }
        }
        rule.onAllNodesWithText("2", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithText("3", useUnmergedTree = true).assertCountEquals(0)

        rule.runOnIdle { showUpHints = true }
        rule.waitForIdle()
        rule.onAllNodesWithText("2", useUnmergedTree = true).assertCountEquals(1)
        rule.onAllNodesWithText("3", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun switchingFromPhrasesToClipboardSwitchesDirectlyAndLandsOnAllTab() {
        // #874/#861: 先点「常用语」再点「剪贴板」，应直接切到剪贴板「全部」分组且不把常用语位置污染为普通浏览记忆。
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = KeyboardViewModel(app)
        val groupStore = ClipboardGroupStore.getInstance(app)
        val manager = ClipboardManager.getInstance(app)
        manager.clearBoardPosition()
        val groupName = "常用语测试组"
        groupStore.idForName(groupName)

        // 1. 点击工具栏「常用语」打开OverlayRoute.Clipboard(0, phrases = true)
        vm.toggleOverlay(OverlayRoute.Clipboard(0, phrases = true))
        val page1 = vm.page.value as KeyboardPage.Overlay
        assertEquals(OverlayRoute.Clipboard(0, phrases = true), page1.route)

        // 2. 在常用语打开状态下直接点击「剪贴板」：不关闭面板，直接切到 phrases = false
        vm.toggleOverlay(OverlayRoute.Clipboard(0, phrases = false))
        val page2 = vm.page.value as KeyboardPage.Overlay
        assertEquals(OverlayRoute.Clipboard(0, phrases = false), page2.route)

        // 3. 再次点击「剪贴板」：收起回到主键盘
        vm.toggleOverlay(OverlayRoute.Clipboard(0, phrases = false))
        assertTrue(vm.page.value is KeyboardPage.Main)

        // 4. 渲染验证：phrases = true 时不污染 manager.boardPosition，切到 phrases = false 时回到「全部」
        var phrasesMode by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                ClipboardView(
                    clipboardItems = emptyList(),
                    quickSendItems = emptyList(),
                    selectedTab = 0,
                    backgroundColor = Color.Black,
                    keyTextColor = Color.White,
                    keyBgColor = Color.DarkGray,
                    viewModel = vm,
                    onSelectItem = {},
                    onSplitWords = { _, _ -> },
                    phrases = phrasesMode,
                    modifier = Modifier.requiredSize(380.dp, 320.dp),
                )
            }
        }
        rule.waitForIdle()
        assertNull("常用语入口不应改写普通剪贴板浏览位置", manager.boardPosition)

        rule.runOnIdle { phrasesMode = false }
        rule.waitForIdle()
        assertTrue(
            "切到剪贴板后应落在全部标签而非残留常用语分组: ${manager.boardPosition}",
            manager.boardPosition == null || manager.boardPosition?.tabKey == "cat:ALL"
        )
    }

    @Test fun simplifiedDictionarySchemesCoverT9AndExcludeNativeTraditionalSchemes() {
        // #698/#828: 词库为简体的方案开繁体输出时按简体记词，仓颉/注音原码表为繁体不转换。
        assertTrue(InputScheme.PINYIN in SIMPLIFIED_DICTIONARY_SCHEMES)
        assertTrue(InputScheme.DOUBLE_PINYIN in SIMPLIFIED_DICTIONARY_SCHEMES)
        assertTrue(InputScheme.STROKE in SIMPLIFIED_DICTIONARY_SCHEMES)
        assertFalse(InputScheme.CANGJIE in SIMPLIFIED_DICTIONARY_SCHEMES)
        assertFalse(InputScheme.ZHUYIN in SIMPLIFIED_DICTIONARY_SCHEMES)
        // 光标前的字给整句模型看的写法：注音的词库和模型也是简体的。
        for (scheme in SIMPLIFIED_DICTIONARY_SCHEMES + InputScheme.ZHUYIN)
            assertTrue(scheme.name, com.kingzcheung.xime.service.readsContextAsSimplified(scheme))
        assertFalse(com.kingzcheung.xime.service.readsContextAsSimplified(InputScheme.CANGJIE))

        assertEquals("這裡", com.kingzcheung.xime.rime.resolveLearnedText("這裡", learnAsSimplified = false) { "这里" })
        assertEquals("这里", com.kingzcheung.xime.rime.resolveLearnedText("這裡", learnAsSimplified = true) { "这里" })
    }
}
