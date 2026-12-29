package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Insets
import android.provider.Settings
import android.view.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.KeyboardPanelLaunch
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.extractBottomInset
import com.kingzcheung.xime.service.fixedKeyboardBottomInsetPx
import com.kingzcheung.xime.service.fixedKeyboardTopPx
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction
import com.kingzcheung.xime.ui.keyboard.KeyboardView
import com.kingzcheung.xime.ui.settings.LayoutDisplaySettingsContent
import com.kingzcheung.xime.ui.settings.SettingsSearchFocus
import com.kingzcheung.xime.ui.settings.SettingsSearchIndex
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "sw360dp-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardBottomEdgeRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun emojiLockReturnsOnlyAfterSelectingAnEmoji() {
        val app = rule.activity.application
        AppFonts.initialize(app)
        val selections = mutableListOf<String>()
        var closed = 0
        var searches = 0
        val width = mutableIntStateOf(360)
        val height = mutableIntStateOf(228)
        val recent = com.kingzcheung.xime.data.RecentUsageStore
        val actions = mutableListOf<String>()
        val deleted = mutableListOf<String?>()
        val faces = ArrayDeque(listOf("(^_^)"))
        "😄 😃 😀 😁 😆 😅 😂 🤣 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 😊"
            .split(" ").forEach { recent.record(app, recent.KEY_RECENT_EMOJIS, it) }
        SettingsPreferences.setSymbolReturnAfterPickEnabled(app, true)
        assertTrue(!SettingsPreferences.isEmojiReturnAfterPickEnabled(app))
        rule.setContent {
            com.kingzcheung.xime.ui.keyboard.EmojiKeyboardLayout(
                onEmojiSelect = { selections.add(it) }, onBack = { closed++ },
                onAction = { actions.add(it) }, enterKeyText = "发送",
                pickedKaomoji = faces, onDeleteFace = { deleted.add(it); it },
                onOpenSearch = { searches++ }, backgroundColor = Color.White, textColor = Color.Black,
                accentColor = Color(0xFF6744CC), modifier = Modifier.size(width.intValue.dp, height.intValue.dp).testTag("emoji-test"))
        }
        fun pick() = rule.onNodeWithText("😊", useUnmergedTree = true).performTouchInput { click() }
        pick()
        rule.runOnIdle { assertEquals(0, closed) }
        rule.onNodeWithTag("emoji-lock").performClick()
        rule.onNodeWithTag("emoji-search").performClick()
        rule.onNodeWithTag("expression-delete").performClick()
        rule.runOnIdle {
            assertTrue(SettingsPreferences.isEmojiReturnAfterPickEnabled(app))
            assertEquals(1, searches)
            assertEquals(0, closed)
        }
        fun checkLayout(pages: String) {
            fun bounds(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            val grid = bounds(pages)
            val bar = bounds("expression-controls")
            val buttons = listOf("delete", "emoji", "kaomoji", "enter").map { bounds("expression-$it") }
            assertTrue(buttons.all { it.left >= grid.right && it.left >= bar.right && it.width > 0 })
            assertTrue(buttons.zipWithNext().all { (a, b) -> a.bottom <= b.top && a.left == b.left })
            // 表情从上面工具栏打开：分类栏在上面，和右列第一个键齐顶；内容在下面，和回车齐底（他 12-13）。
            assertEquals(bar.top, buttons.first().top, 1f)
            assertEquals(bar.bottom, grid.top, 1f)
            assertEquals(grid.bottom, buttons.last().bottom, 1f)
        }
        checkLayout("emoji-pages")
        rule.onNodeWithTag("expression-enter").performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf("delete", "enter"), actions); assertEquals(0, closed) }
        save("emoji-open", "emoji-test")
        pick()
        rule.runOnIdle {
            assertEquals(listOf("😊", "😊"), selections)
            assertEquals(1, closed)
            width.intValue = 240
        }
        rule.onNodeWithTag("emoji-lock").assertIsDisplayed().performClick()
        rule.onNodeWithTag("expression-delete").assertIsDisplayed()
        rule.onNodeWithTag("emoji-category:0", true).assertIsDisplayed()
        rule.runOnIdle {
            assertTrue(!SettingsPreferences.isEmojiReturnAfterPickEnabled(app))
            assertTrue(SettingsPreferences.isSymbolReturnAfterPickEnabled(app))
        }
        checkLayout("emoji-pages")
        save("emoji-locked-narrow", "emoji-test")
        rule.onNodeWithTag("expression-kaomoji").performTouchInput { click() }
        checkLayout("kaomoji-pages")
        save("emoji-faces-narrow", "emoji-test")
        rule.onNodeWithTag("expression-delete").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        rule.runOnIdle {
            assertEquals(listOf("(^_^)"), deleted)
            assertTrue(faces.isEmpty())
        }
        rule.onNodeWithTag("expression-emoji").performClick()
        rule.runOnIdle { height.intValue = 164 }
        checkLayout("emoji-pages")
        save("emoji-short", "emoji-test")
    }

    @Test fun emojiModeSelectionStandsOutFromFunctionKeysAcrossThemes() {
        val app = rule.activity.application
        AppFonts.initialize(app)
        val recent = com.kingzcheung.xime.data.RecentUsageStore
        "😄 😃 😀 😁 😆 😅 😂 🤣 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨"
            .split(" ").forEach { recent.record(app, recent.KEY_RECENT_EMOJIS, it) }
        val pureBlack = com.kingzcheung.xime.ui.theme.PureBlackTheme.create()
        val softBlue = com.kingzcheung.xime.ui.theme.SoftBlueTheme.create()
        val schemeState = mutableStateOf(pureBlack)
        val darkState = mutableStateOf(true)
        val glassState = mutableStateOf(false)
        rule.setContent {
            val scheme = schemeState.value
            val dark = darkState.value
            val bg = if (dark) scheme.keyboardBgDark else scheme.keyboardBgLight
            val keyBg = if (dark) scheme.keyBgDark else scheme.keyBgLight
            val fnBg = if (dark) scheme.specialKeyDark else scheme.specialKeyLight
            val fnFg = if (dark) (scheme.specialKeyTextColorDark ?: Color.White)
                else (scheme.specialKeyTextColorLight ?: scheme.keyTextColorLight)
            val txt = if (dark) scheme.keyTextColorDark else scheme.keyTextColorLight
            val accent = if (dark) scheme.accentDark else scheme.accentLight
            val glass = com.kingzcheung.xime.settings.FrostedGlassConfig.defaults(dark, glassState.value)
            val palette = com.kingzcheung.xime.ui.theme.KeyboardPalette(
                background = bg, key = keyBg, text = txt, accent = accent,
                function = fnBg, functionText = fnFg, enter = fnBg,
                candidateText = txt, selectedText = accent, surface = bg,
            )
            androidx.compose.runtime.CompositionLocalProvider(
                com.kingzcheung.xime.ui.theme.LocalKeyboardPalette provides palette,
                com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences provides
                    com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences(frostedGlass = glass),
            ) {
                com.kingzcheung.xime.ui.keyboard.EmojiKeyboardLayout(
                    onEmojiSelect = {}, onBack = {}, onOpenSearch = {},
                    backgroundColor = bg, textColor = txt, accentColor = accent,
                    keyBgColor = keyBg, specialKeyBackgroundColor = fnBg, specialKeyTextColor = fnFg,
                    modifier = Modifier.size(360.dp, 228.dp).testTag("emoji-theme-test"),
                )
            }
        }
        fun cornerFill(bitmap: Bitmap, tag: String): Int {
            val r = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
            return bitmap.getPixel((r.left + 8f).roundToInt(), (r.top + 8f).roundToInt())
        }
        fun channelDiff(a: Int, b: Int): Int = maxOf(
            kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)),
            kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)),
            kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)),
        )
        // 纯黑深色：默认 Emoji 选中（亮底黑字），颜文字与上下删除/回车同为功能键深灰，不再混淆。
        rule.waitForIdle()
        val darkEmojiBmp = captureWindow()
        val delPx = cornerFill(darkEmojiBmp, "expression-delete")
        val emojiPx = cornerFill(darkEmojiBmp, "expression-emoji")
        val kaomojiPx = cornerFill(darkEmojiBmp, "expression-kaomoji")
        assertTrue("未选中的颜文字键应与删除功能键同底色", channelDiff(kaomojiPx, delPx) <= 4)
        assertTrue("选中的 Emoji 键应与功能键明显拉开", channelDiff(emojiPx, delPx) >= 120)
        assertTrue("选中的 Emoji 键应与未选中颜文字键明显拉开", channelDiff(emojiPx, kaomojiPx) >= 120)
        save("emoji-mode-pure-black-dark-emoji", "emoji-theme-test")

        // 切到颜文字：高亮反转到颜文字键，Emoji 回到功能键底色。
        rule.onNodeWithTag("expression-kaomoji").performTouchInput { click() }
        rule.waitForIdle()
        val darkKaomojiBmp = captureWindow()
        assertTrue("切走后 Emoji 键回到功能键底色",
            channelDiff(cornerFill(darkKaomojiBmp, "expression-emoji"), cornerFill(darkKaomojiBmp, "expression-delete")) <= 4)
        assertTrue("选中后的颜文字键应与功能键明显拉开",
            channelDiff(cornerFill(darkKaomojiBmp, "expression-kaomoji"), cornerFill(darkKaomojiBmp, "expression-delete")) >= 120)
        save("emoji-mode-pure-black-dark-kaomoji", "emoji-theme-test")

        // 切回 Emoji，依次截黑白浅色、柔和蓝深色与黑白深色毛玻璃供视觉核对。
        rule.onNodeWithTag("expression-emoji").performTouchInput { click() }
        rule.runOnIdle { darkState.value = false }
        rule.waitForIdle()
        val lightBmp = captureWindow()
        assertTrue("黑白浅色选中态应与浅灰功能键明显拉开",
            channelDiff(cornerFill(lightBmp, "expression-emoji"), cornerFill(lightBmp, "expression-delete")) >= 100)
        save("emoji-mode-pure-black-light", "emoji-theme-test")

        rule.runOnIdle { schemeState.value = softBlue; darkState.value = true }
        rule.waitForIdle()
        save("emoji-mode-soft-blue-dark", "emoji-theme-test")

        rule.runOnIdle { schemeState.value = pureBlack; darkState.value = true; glassState.value = true }
        rule.waitForIdle()
        save("emoji-mode-pure-black-glass", "emoji-theme-test")
    }

    @Test fun emojiReturnSettingIsReachableAndIndependentOfSymbols() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context)
        AppFonts.initialize(context)
        val title = "选完 Emoji 自动返回"
        SettingsSearchFocus.open(SettingsSearchIndex.first { it.title == title })
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                LayoutDisplaySettingsContent(onBack = {})
            }
        }
        val anchor = rule.onNodeWithTag("settings-search-anchor:$title")
        rule.waitUntil(5_000) { anchor.isDisplayed() }
        anchor.performTouchInput { click() }
        rule.runOnIdle {
            assertTrue(SettingsPreferences.isEmojiReturnAfterPickEnabled(context))
            assertTrue(!SettingsPreferences.isSymbolReturnAfterPickEnabled(context))
        }
        save("emoji-settings")
    }

    @Test fun bottomPositionIsReachableFromSettingsSearch() {
        val context = rule.activity
        KeyboardThemes.initFromConfig(context)
        AppFonts.initialize(context)
        val title = "额外抬高键盘"
        SettingsSearchFocus.open(SettingsSearchIndex.first { it.title == title })
        rule.setContent { XimeTheme(darkTheme = false, themeId = "soft_blue") {
            LayoutDisplaySettingsContent(onBack = {}, initialPage = "bottom_gap")
        } }
        val anchor = rule.onNodeWithTag("settings-search-anchor:$title")
        rule.waitUntil(4_000) { anchor.isDisplayed() }
        rule.onNodeWithText("额外抬高 0 dp").assertIsDisplayed()
        rule.onNodeWithText("抬高").performClick()
        assertEquals(2, SettingsPreferences.getKeyboardBottomPaddingDp(context))
        rule.onNodeWithText("额外抬高 2 dp").assertIsDisplayed()
        save("bottom-position-setting")
        rule.onNodeWithText("降低").performClick()
        assertEquals(0, SettingsPreferences.getKeyboardBottomPaddingDp(context))
    }

    @Test fun anOldEdgeOffUserStartsOnKeepButtons() {
        val context = rule.activity
        SettingsPreferences.setEdgeToEdgeKeyboard(context, false)
        assertEquals(SettingsPreferences.KeyboardBottomPosition.KEEP_BUTTONS, SettingsPreferences.keyboardBottomPosition(context))
    }

    @Test fun eachPositionCanBeFineTunedDownToZeroAndResetGoesBackToAuto() {
        val app = rule.activity.application
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        SettingsPreferences.setKeyboardBottomPosition(app, SettingsPreferences.KeyboardBottomPosition.KEEP_BUTTONS)
        SettingsPreferences.setKeyboardBottomPaddingDp(app, 4)
        val entry = SettingsSearchIndex.first { it.title == "底部留白校准" }
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                LayoutDisplaySettingsContent(onBack = {}, initialPage = entry.target.substringAfter("?page="))
            }
        }
        val section = rule.onNodeWithTag("settings-search-anchor:固定键盘")
        rule.waitUntil(4_000) { section.isDisplayed() }
        val down = rule.onNodeWithText("降低")
        rule.onNodeWithText("额外抬高 4 dp").assertIsDisplayed()
        down.performTouchInput { click(center) }
        rule.onNodeWithText("额外抬高 2 dp").assertIsDisplayed()
        down.performTouchInput { click(center) }
        rule.onNodeWithText("额外抬高 0 dp").assertIsDisplayed()
        down.assertIsNotEnabled()
        if (System.getenv("CYIME_RENDER_OUT") != null) {
            rule.mainClock.advanceTimeBy(3_000)
            rule.waitForIdle()
            save("bottom-recovery-settings")
        }
        rule.onNodeWithTag("bottom-calibration-reset").performClick()
        assertEquals(SettingsPreferences.KeyboardBottomPosition.AUTO, SettingsPreferences.keyboardBottomPosition(app))
        assertEquals(true, SettingsPreferences.edgeToEdgeKeyboard(app))
        assertEquals(0, SettingsPreferences.getKeyboardBottomAdjustmentDp(app))
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        assertEquals(null, KeyboardPanelLaunch.take())
    }

    @Test fun aShortFixedKeyboardMovesDownWithoutShrinkingKeysAndEnterStillWorks() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val viewModel = spy(KeyboardViewModel(app))
        val pressed = mutableListOf<String>()
        val callbacks = KeyboardCallbacks(onKeyPress = { key, _ -> pressed.add(key) }, onCandidateSelect = {})
        val t9 = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        doReturn(t9).whenever(viewModel).bindT9Controller(callbacks)
        val candidates = mutableStateOf(CandidateState(inputText = "ntm",
            candidates = listOf("南天门", "你听吗", "你听么"), isComposing = true))
        val insets = WindowInsets.Builder()
            .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 48))
            .setInsets(WindowInsets.Type.tappableElement(), Insets.of(0, 0, 0, 48)).build()
        val gestureOnlyInsets = WindowInsets.Builder()
            .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 48)).build()
        val win = rule.activity.window
        Settings.Secure.putInt(app.contentResolver, "navigation_mode", 2)
        val normal = extractBottomInset(insets, win)
        val bottom = mutableIntStateOf(fixedKeyboardBottomInsetPx(insets, win, normal))
        val schema = mutableStateOf("rime_ice")
        rule.setContent {
            Box(Modifier.size(360.dp, 300.dp).background(Color.DarkGray).testTag("viewport")) {
                KeyboardView(viewModel, KeyboardUiState(keyboardHeightDp = 244, currentSchemaId = schema.value,
                    isDarkTheme = true), callbacks, candidateState = candidates, inputSessionManagedByHost = true,
                    modifier = Modifier.align(Alignment.BottomCenter).offset(y = -bottom.intValue.dp)
                        .size(360.dp, 244.dp))
            }
        }
        val enter = rule.onNodeWithTag("qwerty-enter-key", true)
        // 让宿主始终保持 300px，模拟切屏后比实际键盘高的旧容器。
        fun checkReportedTop() {
            val host = rule.onNodeWithTag("viewport").fetchSemanticsNode().boundsInWindow
            val card = rule.onNodeWithTag("fixed-keyboard-card", true).fetchSemanticsNode().boundsInWindow
            val bounds = android.graphics.Rect(card.left.roundToInt(), card.top.roundToInt(),
                card.right.roundToInt(), card.bottom.roundToInt())
            val top = fixedKeyboardTopPx(host.top.roundToInt(), 300, 300, host.bottom.roundToInt(),
                bounds, 244, bottom.intValue)
            assertEquals(host.bottom - bottom.intValue - 244, top.toFloat(), 0.5f)
            assertEquals(card.top, top.toFloat(), 0.5f)
        }
        checkReportedTop()
        val initial = enter.fetchSemanticsNode().boundsInRoot
        val word = rule.onNodeWithText("南天门", useUnmergedTree = true)
        val initialWord = word.fetchSemanticsNode().boundsInRoot.width
        save("bottom-automatic", "viewport")
        rule.runOnIdle {
            bottom.intValue = fixedKeyboardBottomInsetPx(gestureOnlyInsets, win, extractBottomInset(gestureOnlyInsets, win))
            SettingsPreferences.setCandidateTextSize(app, 14)
        }
        val lowered = enter.fetchSemanticsNode().boundsInRoot
        checkReportedTop()
        assertEquals(0, bottom.intValue)
        assertEquals(48f, lowered.bottom - initial.bottom, 0.5f)
        assertEquals(initial.height, lowered.height, 0.5f)
        assertTrue(word.fetchSemanticsNode().boundsInRoot.width < initialWord)
        enter.performTouchInput { click(center) }
        assertEquals(listOf("enter"), pressed)
        save("bottom-edge-14sp", "viewport")

        rule.runOnIdle {
            val more = listOf("能听吗", "你听没", "难听吗", "能听么", "你听嘛", "你太慢", "你同意吗")
            candidates.value = candidates.value.copy(expandedCandidatesLoaded = true,
                expandedCandidates = (candidates.value.candidates + more).map { RimeCandidate(it, "") })
            viewModel.setCandidatePageExpanded(true)
        }
        // The first few words remain in the strip. Later ones appear in the expanded grid.
        rule.onNodeWithTag("expanded-candidate:8", true).assertIsDisplayed()
        rule.onNodeWithTag("expanded-enter-key", true).assertIsDisplayed()
        save("bottom-expanded", "viewport")
        rule.runOnIdle { viewModel.setCandidatePageExpanded(false) }
        for ((id, bottomKey) in listOf("pinyin_14jian" to "qwerty-enter-key", "t9_pinyin" to "t9-zero-key")) {
            rule.runOnIdle {
                schema.value = id
                viewModel.dispatch(KeyboardDispatchAction.InputSessionStarted(false, id))
            }
            val bounds = rule.onNodeWithTag(bottomKey, true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.bottom <= rule.onNodeWithTag("viewport").fetchSemanticsNode().boundsInRoot.bottom)
            save("bottom-$id", "viewport")
        }
        rule.runOnIdle { viewModel.dispatch(KeyboardDispatchAction.ShowNumber) }
        rule.onNodeWithTag("number-zero", true).assertIsDisplayed()
        save("bottom-number", "viewport")
        rule.runOnIdle { viewModel.dispatch(KeyboardDispatchAction.ShowCommonSymbol) }
        rule.waitForIdle()
        save("bottom-symbol", "viewport")
    }

    @Test fun bottomButtonsSettingIsReachableFromSearch() {
        val app = rule.activity.application
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val entry = SettingsSearchIndex.first { it.title == "键盘底部按钮" }
        SettingsSearchFocus.open(entry)
        rule.setContent { XimeTheme(darkTheme = true, themeId = "soft_blue") {
            com.kingzcheung.xime.ui.settings.KeyboardPanelSettingsContent(KeyboardPanelLaunch.Panel.ARRANGE) {}
        } }
        rule.onNodeWithText(entry.title).assertIsDisplayed().performClick()
        assertTrue(SettingsPreferences.isBottomRowEnabled(app))
        save("shared-setting")
    }

    @Test fun shortcutsShareTheCursorStripAcrossLayoutsAndStayTappableUnderPanels() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        SettingsPreferences.getPrefsPublic(app).edit().putBoolean(
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.BOTTOM_LIFT_CURSOR_KEY, true).apply()
        val vm = spy(KeyboardViewModel(app))
        var moves = 0
        var taps = 0
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {},
            onCursorMove = { moves += it }, onSettings = { taps++ }, onUpdateQuickActions = {})
        val t9 = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        doReturn(t9).whenever(vm).bindT9Controller(callbacks)
        val schema = mutableStateOf("rime_ice")
        val buttons = mutableStateOf(listOf("edit", "blank1", "settings"))
        val padding = mutableIntStateOf(56)
        val height = mutableIntStateOf(252)
        val enabled = mutableStateOf(false)
        val candidates = mutableStateOf(CandidateState())
        rule.setContent {
            val row = if (enabled.value) maxOf(44, padding.intValue) else 0
            val state = KeyboardUiState(currentSchemaId = schema.value, isDarkTheme = true, themeId = "lavender_purple",
                keyboardHeightDp = height.intValue, keyboardBottomPaddingDp = padding.intValue, bottomRowDp = row,
                bottomButtons = if (enabled.value) buttons.value else emptyList(), isSttEnabled = true,
                toolbarButtons = if ("edit" in buttons.value) listOf("emoji")
                    else listOf("schema", "emoji", "edit", "clipboard", "voice"))
            XimeTheme(darkTheme = state.isDarkTheme, themeId = state.themeId) {
                KeyboardView(vm, state, callbacks, candidateState = candidates, inputSessionManagedByHost = true,
                    modifier = Modifier.size(360.dp, (height.intValue + maxOf(row, padding.intValue)).dp).testTag("shared-host"))
            }
        }
        fun node(tag: String) = rule.onNodeWithTag(tag, true)
        fun bounds(tag: String) = node(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val original = bounds("qwerty-enter-key")
        rule.runOnIdle { enabled.value = true }
        assertEquals(original, bounds("qwerty-enter-key"))
        fun checkShared(name: String, leftId: String = "edit", rightId: String = "settings") {
            val row = bounds("keyboard-bottom-row")
            val strip = bounds("bottom-lift-cursor")
            assertEquals(bounds("shared-host").bottom, row.bottom, 1f)
            assertEquals(maxOf(44, padding.intValue).toFloat(), row.height, 1f)
            assertEquals(row.center.x, strip.center.x, 1f)
            assertEquals(row.center.y, strip.center.y, 1f)
            val left = bounds("toolbar-visual:$leftId")
            val right = bounds("toolbar-visual:$rightId")
            assertEquals(row.width, strip.width, 1f)
            fun expected(id: String) = row.left + row.width * (buttons.value.indexOf(id) + 0.5f) / buttons.value.size
            assertEquals(expected(leftId), left.center.x, 1f)
            assertEquals(expected(rightId), right.center.x, 1f)
            assertEquals(row.center.y, left.center.y, 1f)
            assertEquals(row.center.y, right.center.y, 1f)
            save("shared-$name", "shared-host")
        }
        checkShared("26")
        node("bottom-lift-cursor").performTouchInput {
            down(centerLeft + Offset(4f, 0f))
            moveTo(center)
            moveTo(centerRight - Offset(4f, 0f))
            up()
        }
        rule.runOnIdle { assertTrue(moves > 0); assertEquals(0, taps) }
        node("toolbar-visual:edit").performTouchInput { click(center) }
        rule.waitForIdle()
        assertTrue(bounds("keyboard-overlay").bottom <= bounds("keyboard-bottom-row").top + 1)
        checkShared("edit")
        node("toolbar-visual:settings").performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(1, taps)
            padding.intValue = 24
            buttons.value = listOf("edit", "blank1", "settings", "blank2")
        }
        for (id in listOf("pinyin_14jian", "t9_pinyin")) {
            rule.runOnIdle {
                schema.value = id
                vm.dispatch(KeyboardDispatchAction.InputSessionStarted(false, id))
            }
            checkShared(id)
        }
        rule.runOnIdle {
            buttons.value = listOf("ocr", "blank1", "phrases")
            padding.intValue = 0
        }
        checkShared("ocr-phrases", "ocr", "phrases")
        rule.runOnIdle {
            val words = listOf("你好", "你号", "你好呀", "你还", "拟好", "你好啊", "你好吗", "你还有", "你好吧")
            candidates.value = CandidateState(inputText = "nihao", candidates = words, isComposing = true,
                expandedCandidatesLoaded = true, expandedCandidates = words.map { RimeCandidate(it, "") })
            vm.setCandidatePageExpanded(true)
        }
        assertTrue(bounds("expanded-enter-key").bottom <= bounds("keyboard-bottom-row").top + 1)
        checkShared("expanded", "ocr", "phrases")
        rule.runOnIdle {
            vm.setCandidatePageExpanded(false)
            candidates.value = CandidateState()
            buttons.value = listOf("edit", "ocr", "phrases", "settings")
            vm.dispatch(KeyboardDispatchAction.ShowNumber)
        }
        checkShared("number")
        rule.runOnIdle { vm.dispatch(KeyboardDispatchAction.ShowCommonSymbol) }
        checkShared("common-symbol")
        rule.runOnIdle {
            buttons.value = listOf("ocr", "blank1", "phrases", "blank2")
            vm.showOverlay(OverlayRoute.Symbol)
        }
        checkShared("symbol-compact", "ocr", "phrases")
        for (pair in listOf("（）", "《》", "【】")) {
            val layouts = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(pair, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("成对键须完整显示 $pair", !layouts.single().hasVisualOverflow)
        }
        rule.runOnIdle { height.intValue = 272 }
        checkShared("symbol", "ocr", "phrases")
        val footer = bounds("keyboard-bottom-row")
        val enter = bounds("symbol-enter")
        assertTrue(enter.bottom <= footer.top + 1f)
        for (key in listOf("symbol-delete", "symbol-lock", "symbol-space")) {
            assertEquals(enter.right, bounds(key).right, 2f)
        }
        val positions = listOf("toolbar-visual:ocr", "toolbar-visual:phrases").map { bounds(it).center }
        assertEquals(footer.width / 8f, positions[0].x - footer.left, 1f)
        assertEquals(footer.width * 5f / 8f, positions[1].x - footer.left, 1f)
        val rowWindow = node("keyboard-bottom-row").fetchSemanticsNode().boundsInWindow
        val image = captureWindow()
        val y = rowWindow.top.roundToInt() + 8
        val blankColor = image.getPixel((rowWindow.left + rowWindow.width * .875f).roundToInt(), y)
        assertEquals(blankColor, image.getPixel(rowWindow.center.x.roundToInt(), y))
        assertEquals(blankColor, image.getPixel((rowWindow.left + rowWindow.width * .375f).roundToInt(), y))
        val before = moves
        node("keyboard-bottom-row").performTouchInput {
            down(Offset(width * .375f, center.y))
            moveTo(center)
            moveTo(Offset(width * .875f, center.y))
            up()
        }
        rule.runOnIdle { assertTrue(moves > before) }
        assertEquals(enter, bounds("symbol-enter"))
        rule.runOnIdle {
            SettingsPreferences.getPrefsPublic(app).edit().putBoolean(
                com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.BOTTOM_LIFT_CURSOR_KEY, false).apply()
        }
        node("bottom-lift-cursor").assertDoesNotExist()
        assertEquals(positions, listOf("toolbar-visual:ocr", "toolbar-visual:phrases").map { bounds(it).center })
        save("shared-buttons-only", "shared-host")
    }

    @Config(qualifiers = "sw800dp-w800dp-h1200dp-mdpi")
    @Test fun bottomShortcutsKeepTheirSlotsDuringReorderAndOverflow() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        SettingsPreferences.getPrefsPublic(app).edit().putBoolean(
            com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences.BOTTOM_LIFT_CURSOR_KEY, true).apply()
        val vm = spy(KeyboardViewModel(app))
        val width = mutableIntStateOf(800)
        val buttons = mutableStateOf(listOf("edit", "ocr", "phrases", "settings"))
        var saves = 0
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {},
            onCursorMove = {}, onUpdateQuickActions = { saves++; buttons.value = it.bottom })
        doReturn(mock<T9InputController>()).whenever(vm).bindT9Controller(callbacks)
        rule.setContent {
            val state = KeyboardUiState(keyboardHeightDp = 360, keyboardBottomPaddingDp = 60, bottomRowDp = 60,
                bottomButtons = buttons.value, toolbarButtons = listOf("emoji"), isDarkTheme = false)
            XimeTheme(darkTheme = false, themeId = state.themeId) {
                KeyboardView(vm, state, callbacks, inputSessionManagedByHost = true,
                    modifier = Modifier.size(width.intValue.dp, 420.dp).testTag("shared-tablet"))
            }
        }
        fun node(tag: String) = rule.onNodeWithTag(tag, true)
        fun rect(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot
        val slider = rect("bottom-lift-cursor")
        assertEquals(400f, slider.center.x, 1f)
        save("shared-tablet", "shared-tablet")
        val from = rect("toolbar-visual:edit").center
        val to = rect("toolbar-visual:settings").center
        val row = node("keyboard-bottom-row")
        val origin = rect("keyboard-bottom-row").topLeft
        row.performTouchInput { down(from - origin) }
        rule.mainClock.advanceTimeBy(2100)
        row.performTouchInput { moveTo(to - origin); up() }
        rule.runOnIdle {
            assertEquals(1, saves)
            assertEquals(listOf("ocr", "phrases", "settings", "edit"), buttons.value)
        }
        assertEquals(slider, rect("bottom-lift-cursor"))
        rule.runOnIdle {
            width.intValue = 240
            buttons.value = listOf("blank1", "ocr", "phrases", "settings", "blank2")
        }
        assertEquals(120f, rect("toolbar-visual:phrases").center.x, 1f)
        val window = node("keyboard-bottom-row").fetchSemanticsNode().boundsInWindow
        val image = captureWindow()
        val midY = window.center.y.roundToInt()
        // 两侧空格都不应冒出一个假的短横键，三个按钮仍在第二、三、四格。
        for (x in listOf(24, 216)) {
            val midX = window.left.roundToInt() + x
            assertEquals(image.getPixel(midX, midY - 8), image.getPixel(midX, midY))
        }
        save("shared-middle", "shared-tablet")
        rule.runOnIdle { buttons.value = listOf("edit", "ocr", "blank1", "blank2", "phrases", "blank3", "blank4", "settings") }
        val narrow = rect("bottom-lift-cursor")
        assertEquals(120f, narrow.center.x, 1f)
        val initialX = rect("toolbar-visual:phrases").center.x
        row.performTouchInput { down(Offset(54f, 25f)); moveTo(Offset(30f, 25f)); moveTo(Offset(5f, 25f)); up() }
        assertTrue(rect("toolbar-visual:phrases").center.x < initialX)
        rule.waitForIdle()
        assertEquals(narrow, rect("bottom-lift-cursor"))
        assertEquals(1, saves)
        save("shared-narrow", "shared-tablet")
    }

    @Test fun floatingDragBarLeavesTheBottomRowTappableAtItsLowerEdge() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val viewModel = spy(KeyboardViewModel(app))
        val pressed = mutableListOf<String>()
        val callbacks = KeyboardCallbacks(onKeyPress = { key, _ -> pressed.add(key) }, onCandidateSelect = {})
        val t9 = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        doReturn(t9).whenever(viewModel).bindT9Controller(callbacks)
        val schema = mutableStateOf("rime_ice")
        rule.setContent {
            KeyboardView(viewModel, KeyboardUiState(isFloatingMode = true, keyboardWidthDp = 320, keyboardHeightDp = 244,
                floatingOffsetY = 18, floatingMinOffsetY = 18, currentSchemaId = schema.value, isDarkTheme = true),
                callbacks, inputSessionManagedByHost = true, modifier = Modifier.size(360.dp, 400.dp).testTag("float-host"))
        }
        for ((id, tag) in listOf("rime_ice" to "qwerty-enter-key", "pinyin_14jian" to "qwerty-enter-key",
            "t9_pinyin" to "t9-zero-key")) {
            rule.runOnIdle {
                viewModel.dispatch(KeyboardDispatchAction.InputSessionStarted(false, id))
                schema.value = id
            }
            val key = rule.onNodeWithTag(tag, true)
            val bounds = key.fetchSemanticsNode().boundsInRoot
            val bar = rule.onNodeWithTag("floating-drag-bar", true).fetchSemanticsNode().boundsInRoot
            assertTrue("$id key=$bounds drag=$bar", bounds.bottom <= bar.top + 1f)
            assertDragIndicatorCentered(id, 16)
            if (tag == "qwerty-enter-key") {
                pressed.clear()
                key.performTouchInput { click(Offset(center.x, height - 2f)) }
                rule.runOnIdle { assertEquals(listOf("enter"), pressed) }
            } else {
                pressed.clear()
                val host = rule.onNodeWithTag("float-host", true)
                val origin = host.fetchSemanticsNode().boundsInRoot.topLeft
                host.performTouchInput { click(Offset(bar.center.x - origin.x, bar.top - origin.y - 10f)) }
                rule.runOnIdle { assertEquals(listOf("space"), pressed) }
            }
        }
        save("floating-bottom-hit-areas", "float-host")
    }

    /** 平板尺寸的悬浮键盘：保留原有底栏高度，短横条与底栏中心重合。 */
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-mdpi")
    @Test fun floatingDragIndicatorSitsMidwayBelowTheKeysOnTablet() {
        val app = rule.activity.application
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val viewModel = spy(KeyboardViewModel(app))
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {})
        val t9 = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
            on { firstOptions } doReturn emptyList()
        }
        doReturn(t9).whenever(viewModel).bindT9Controller(callbacks)
        val schema = mutableStateOf("rime_ice")
        rule.setContent {
            KeyboardView(viewModel, KeyboardUiState(isFloatingMode = true, keyboardWidthDp = 560, keyboardHeightDp = 300,
                floatingOffsetY = 18, floatingMinOffsetY = 18, currentSchemaId = schema.value, isDarkTheme = true),
                callbacks, inputSessionManagedByHost = true, modifier = Modifier.size(1280.dp, 800.dp).testTag("float-host"))
        }
        for (id in listOf("rime_ice", "t9_pinyin")) {
            rule.runOnIdle {
                viewModel.dispatch(KeyboardDispatchAction.InputSessionStarted(false, id))
                schema.value = id
            }
            assertDragIndicatorCentered(id, 28)
        }
        save("floating-drag-indicator-tablet", "float-host")
    }

    /** The colored footer is a separate painted surface from the keyboard row above it. */
    private fun assertDragIndicatorCentered(id: String, expectedHeightDp: Int) {
        val footer = rule.onNodeWithTag("floating-footer", true).fetchSemanticsNode().boundsInWindow
        val indicator = rule.onNodeWithTag("floating-drag-indicator", true).fetchSemanticsNode().boundsInWindow
        val card = rule.onNodeWithTag("floating-keyboard-card", true).fetchSemanticsNode().boundsInWindow
        val hit = rule.onNodeWithTag("floating-drag-bar", true).fetchSemanticsNode().boundsInWindow
        assertTrue("$id footer includes row clearance", footer.height >= with(rule.density) { expectedHeightDp.dp.toPx() })
        val keyTag = if (id == "t9_pinyin") "t9-enter-key" else "qwerty-enter-key"
        val key = rule.onNodeWithTag(keyTag, true).fetchSemanticsNode().boundsInWindow
        assertTrue("$id lower key=$key painted footer=$footer", footer.top <= key.bottom && footer.top > key.center.y)
        assertEquals("$id footer bottom", card.bottom, footer.bottom, 1f)
        assertEquals("$id indicator centre x", card.center.x, indicator.center.x, 1f)
        assertEquals("$id indicator centre y", footer.center.y, indicator.center.y, 1f)
        assertTrue("$id drag starts below the last key", hit.top >= key.bottom - 1f && hit.top <= indicator.center.y)
        // 底色只铺键区下面那段，不和键区背景叠：玻璃时叠两层会多一条更亮的横条（11-19）。
        val paint = rule.onNodeWithTag("floating-footer-background", true).fetchSemanticsNode().boundsInWindow
        assertTrue("$id footer paint=$paint starts below the keys", paint.top >= key.bottom - 1f)
        assertEquals("$id footer paint bottom", card.bottom, paint.bottom, 1f)
    }

    private fun captureWindow(): Bitmap {
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        return bitmap
    }

    private fun save(name: String, tag: String? = null) {
        val dir = System.getenv("CYIME_RENDER_OUT") ?: return
        val bitmap = captureWindow()
        val visible = tag?.let {
            val r = rule.onNodeWithTag(it).fetchSemanticsNode().boundsInWindow
            Bitmap.createBitmap(bitmap, r.left.roundToInt(), r.top.roundToInt(), r.width.roundToInt(), r.height.roundToInt())
        } ?: bitmap
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { visible.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
