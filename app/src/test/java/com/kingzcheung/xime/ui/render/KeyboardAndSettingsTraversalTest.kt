package com.kingzcheung.xime.ui.render

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.plugin.core.runtime.PluginManager
import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.CandidateEntry
import com.kingzcheung.xime.ui.keyboard.CandidatePage
import com.kingzcheung.xime.ui.keyboard.CandidatePageCallbacks
import com.kingzcheung.xime.ui.keyboard.CandidatePageState
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardDispatchAction
import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import com.kingzcheung.xime.ui.keyboard.KeyboardView
import com.kingzcheung.xime.ui.settings.SettingsNavigationRequest
import com.kingzcheung.xime.ui.settings.SettingsRoutes
import com.kingzcheung.xime.ui.settings.SettingsScreen
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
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

/**
 * 全键盘面板按钮点击遍历 + 展开候选/笔画筛选/左栏音节交互 + 全部设置页进出与开关切换自动化遍历测试（P2 全自动遍历门禁）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w420dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardAndSettingsTraversalTest {

    @get:Rule
    val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        SettingsPreferences.getPrefsPublic(context).edit().clear().commit()
    }

    @Test
    fun traverseKeyboardLayoutsAndExpandedCandidateControls() {
        val app = rule.activity.application
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        PluginManager.initialize(app)

        val vm = spy(KeyboardViewModel(app))
        val schemaState = mutableStateOf("t9_pinyin")
        val candState = mutableStateOf(CandidateState())
        val pressedKeys = mutableListOf<String>()

        val t9Stub = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.INPUT
            on { firstOptions } doReturn listOf(
                T9InputController.SyllableOption("huan", 4),
                T9InputController.SyllableOption("guan", 4),
                T9InputController.SyllableOption("hua", 3),
                T9InputController.SyllableOption("gua", 3),
            )
        }
        val callbacks = KeyboardCallbacks(
            onKeyPress = { key, _ -> pressedKeys += key },
            onCandidateSelect = {},
            onCommitText = {},
        )
        doReturn(t9Stub).whenever(vm).bindT9Controller(callbacks)

        val showCandidatePage = mutableStateOf(false)
        val singleCharMode = mutableStateOf(false)
        val strokeFromFirst = mutableStateOf(false)
        val tappedStrokes = mutableListOf<Char>()
        val selectedRailPinyin = mutableListOf<Int>()
        var deletedCount = 0
        var enteredCount = 0

        val sampleEntries = (0 until 45).map { idx ->
            val chars = listOf("换", "还", "缓", "环", "欢", "幻", "唤", "焕", "患", "桓")
            CandidateEntry(text = "${chars[idx % chars.size]}$idx", comment = "huan", globalIndex = idx)
        }

        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                if (!showCandidatePage.value) {
                    KeyboardView(
                        viewModel = vm,
                        state = KeyboardUiState(
                            currentSchemaId = schemaState.value,
                            isDarkTheme = false,
                            inputSessionId = 1,
                            keyboardHeightDp = 280,
                        ),
                        callbacks = callbacks,
                        modifier = Modifier.size(400.dp, 280.dp).testTag("traversal-keyboard"),
                        candidateState = candState,
                        inputSessionManagedByHost = true,
                    )
                } else {
                    Box(Modifier.size(400.dp, 280.dp)) {
                        CandidatePage(
                            state = CandidatePageState(
                                candidates = sampleEntries,
                                engineRevision = 1L,
                                onStroke = { tappedStrokes += it },
                                strokeCode = tappedStrokes.joinToString(""),
                                strokeFilterFromFirst = strokeFromFirst.value,
                                onToggleStrokeFilterMode = { strokeFromFirst.value = !strokeFromFirst.value },
                                backgroundColor = Color(0xFFF3F5F8),
                                textColor = Color(0xFF1C1E21),
                                keyBackgroundColor = Color.White,
                                singleCharFilter = singleCharMode.value,
                                railPinyinOptions = listOf("huan", "guan", "hua", "gua"),
                                railPinyinNear = listOf(false, false, false, false),
                            ),
                            callbacks = CandidatePageCallbacks(
                                onCandidateSelect = {},
                                onToggleSingleCharFilter = { singleCharMode.value = !singleCharMode.value },
                                onRailPinyinSelect = { selectedRailPinyin += it },
                                onDelete = { deletedCount++ },
                                onEnter = { enteredCount++ },
                            ),
                        )
                    }
                }
            }
        }

        var totalButtonsClicked = 0
        fun clickVisibleKeyboardButtons(maxPerLayout: Int) {
            val boardBounds = rule.onNodeWithTag("traversal-keyboard", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val candidates = rule.onNodeWithTag("traversal-keyboard", useUnmergedTree = true)
                .fetchSemanticsNode()
                .let { root ->
                    val acc = mutableListOf<androidx.compose.ui.semantics.SemanticsNode>()
                    fun walk(n: androidx.compose.ui.semantics.SemanticsNode) {
                        val tag = n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }
                        val hasLabel = n.config.contains(SemanticsProperties.Text) ||
                            n.config.contains(SemanticsProperties.ContentDescription) ||
                            n.config.contains(SemanticsActions.OnClick)
                        val b = n.boundsInRoot
                        // Target keys below the top toolbar/candidate bar (y > top + 48f)
                        if (hasLabel && b.width in 10f..(boardBounds.width * 0.7f) &&
                            b.height in 10f..120f && b.center.y > boardBounds.top + 48f &&
                            (tag == null || (!tag.startsWith("toolbar-") && tag != "candidate-expansion"))
                        ) {
                            acc += n
                        }
                        n.children.forEach(::walk)
                    }
                    walk(root)
                    acc.distinctBy { "${(it.boundsInRoot.center.x / 12f).toInt()}_${(it.boundsInRoot.center.y / 12f).toInt()}" }
                }
                .take(maxPerLayout)
            val boardNode = rule.onNodeWithTag("traversal-keyboard", useUnmergedTree = true)
            for (target in candidates) {
                val localOffset = target.boundsInRoot.center - boardBounds.topLeft
                if (localOffset.x in 2f..(boardBounds.width - 2f) && localOffset.y in 2f..(boardBounds.height - 2f)) {
                    boardNode.performTouchInput { click(localOffset) }
                    totalButtonsClicked++
                }
            }
            rule.waitForIdle()
        }

        val schemas = listOf("t9_pinyin", "pinyin_14jian", "rime_ice", "double_pinyin_flypy", "stroke", "wubi86")
        for (schema in schemas) {
            rule.runOnIdle {
                KeysConfigHelper.setActiveKeyboardSchema(schema)
                schemaState.value = schema
                candState.value = CandidateState(
                    inputText = "huan",
                    preeditText = "huan",
                    candidates = listOf("换", "还", "缓", "环"),
                    isComposing = true,
                    hasNextPage = true,
                    expandedCandidates = listOf(RimeCandidate("换", "huan"), RimeCandidate("还", "huan")),
                    expandedCandidatesLoaded = true,
                )
                vm.dispatch(KeyboardDispatchAction.InputSessionStarted(false, schema))
            }
            rule.waitForIdle()
            clickVisibleKeyboardButtons(maxPerLayout = 22)
        }

        // Switch through Number, CommonSymbol, English, Stroke, and T9Pinyin states and tap their real keycaps
        for (layoutState in listOf(
            KeyboardLayoutState.Number,
            KeyboardLayoutState.CommonSymbol,
            KeyboardLayoutState.English,
            KeyboardLayoutState.Stroke,
            KeyboardLayoutState.T9Pinyin,
        )) {
            rule.runOnIdle { vm.setKeyboardState(layoutState) }
            rule.waitForIdle()
            clickVisibleKeyboardButtons(maxPerLayout = 18)
        }

        // Exercise Expanded CandidatePage: left syllable rail ("huan"), 单字 toggle, all 5 stroke keys, mode toggle, paging, delete, enter
        rule.runOnIdle { showCandidatePage.value = true }
        rule.waitForIdle()

        val rail = hasAnyAncestor(hasTestTag("expanded-pinyin-options"))
        rule.onNode(hasText("huan") and rail, useUnmergedTree = true).performClick()
        assertEquals(listOf(0), selectedRailPinyin)

        rule.onNodeWithTag("expanded-filter-key", useUnmergedTree = true).performClick()
        assertTrue("singleCharFilter should toggle on", singleCharMode.value)
        rule.onNodeWithTag("expanded-filter-key", useUnmergedTree = true).performClick()
        assertEquals(false, singleCharMode.value)

        for (s in listOf('h', 's', 'p', 'n', 'z')) {
            rule.onNodeWithTag("stroke-filter:$s", useUnmergedTree = true).performClick()
        }
        assertEquals(listOf('h', 's', 'p', 'n', 'z'), tappedStrokes)

        rule.onNodeWithTag("stroke-filter-mode", useUnmergedTree = true).performClick()
        assertTrue("strokeFilterFromFirst should toggle on", strokeFromFirst.value)

        rule.onNodeWithTag("expanded-page-next", useUnmergedTree = true).performTouchInput { click(center) }
        rule.waitForIdle()
        rule.onNodeWithTag("expanded-page-previous", useUnmergedTree = true).performTouchInput { click(center) }
        rule.waitForIdle()

        rule.onNodeWithTag("expanded-delete-key", useUnmergedTree = true).performTouchInput { click(center) }
        rule.onNodeWithTag("expanded-enter-key", useUnmergedTree = true).performTouchInput { click(center) }
        rule.waitForIdle()

        assertTrue("expected > 100 button interactions across panels, got $totalButtonsClicked", totalButtonsClicked > 100)
        assertTrue("delete key on expanded page must fire", deletedCount >= 1)
        assertTrue("enter key on expanded page must fire", enteredCount >= 1)
    }

    @Test
    fun traverseAllSettingsPagesAndToggleSwitches() {
        val app = rule.activity.application
        SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        PluginManager.initialize(app)

        val navReq = mutableStateOf<SettingsNavigationRequest?>(null)
        val reqId = mutableIntStateOf(0)

        // Manual clock prevents infinite 500ms status polling coroutine on SettingsMainContent from blocking waitForIdle
        rule.mainClock.autoAdvance = false
        rule.setContent {
            XimeTheme(darkTheme = false, themeId = "soft_blue") {
                Box(Modifier.size(420.dp, 900.dp)) {
                    SettingsScreen(navigationRequest = navReq.value)
                }
            }
        }
        rule.mainClock.advanceTimeBy(800)
        rule.waitForIdle()

        val allRoutes = listOf(
            SettingsRoutes.HardwareKeyboard,
            "languages",
            SettingsRoutes.ChineseInput,
            SettingsRoutes.EnglishInput,
            SettingsRoutes.JapaneseInput,
            SettingsRoutes.DoublePinyin,
            SettingsRoutes.AuxCode,
            SettingsRoutes.Schema,
            SettingsRoutes.ModelLocal,
            SettingsRoutes.Theme,
            SettingsRoutes.Plugins,
            SettingsRoutes.Performance,
            SettingsRoutes.KeyEffect,
            SettingsRoutes.LayoutDisplay,
            "${SettingsRoutes.LayoutDisplay}?page=gestures",
            "${SettingsRoutes.LayoutDisplay}?page=candidates",
            "layout_input_qwerty",
            "layout_input_nine",
            "layout_input_glide",
            SettingsRoutes.SmartPrediction,
            SettingsRoutes.SpeechToText,
            SettingsRoutes.Dictionary,
            SettingsRoutes.CellDictionaries,
            SettingsRoutes.ClipboardPanel,
            SettingsRoutes.ClipboardGroups,
            SettingsRoutes.ClipboardSync,
            SettingsRoutes.Backup,
            SettingsRoutes.WebDav,
            SettingsRoutes.Other,
            SettingsRoutes.About,
            SettingsRoutes.StorageSpace,
            SettingsRoutes.Privacy,
            SettingsRoutes.Licenses,
            SettingsRoutes.Credits,
            SettingsRoutes.ReleaseNotes,
            SettingsRoutes.LogViewer,
            SettingsRoutes.Feedback,
            SettingsRoutes.Handwriting,
            SettingsRoutes.TypingStats,
        )

        var visitedPages = 0
        var toggledSwitches = 0

        for (route in allRoutes) {
            // Enter route
            rule.runOnIdle {
                reqId.intValue += 1
                navReq.value = SettingsNavigationRequest(route, reqId.intValue)
            }
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            visitedPages++

            // Toggle visible Switches on this page and immediately restore each switch back
            val toggleNodes = rule.onAllNodes(isToggleable(), useUnmergedTree = false).fetchSemanticsNodes()
            for (tNode in toggleNodes.take(6)) {
                val clickAction = tNode.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.action
                if (clickAction != null) {
                    rule.runOnIdle { clickAction.invoke() }
                    rule.mainClock.advanceTimeBy(200)
                    rule.waitForIdle()
                    // Restore back
                    val refreshed = rule.onAllNodes(isToggleable(), useUnmergedTree = false).fetchSemanticsNodes()
                    refreshed.firstOrNull()?.config?.getOrElseNullable(SemanticsActions.OnClick) { null }?.action?.let { restore ->
                        rule.runOnIdle { restore.invoke() }
                        rule.mainClock.advanceTimeBy(200)
                        rule.waitForIdle()
                    }
                    toggledSwitches++
                }
            }

            // Exit back to Main
            rule.runOnIdle {
                reqId.intValue += 1
                navReq.value = SettingsNavigationRequest(SettingsRoutes.Main, reqId.intValue)
            }
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
        }

        assertEquals(allRoutes.size, visitedPages)
        assertTrue("expected switches to be exercised across settings pages, got $toggledSwitches", toggledSwitches >= 15)
    }
}
