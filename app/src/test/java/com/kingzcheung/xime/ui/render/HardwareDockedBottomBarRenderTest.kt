package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.ui.keyboard.CandidateBarVisuals
import com.kingzcheung.xime.ui.keyboard.HardwareCandidateGrid
import com.kingzcheung.xime.ui.keyboard.HardwareCandidateRow
import com.kingzcheung.xime.ui.keyboard.HardwareKeyboardToolbar
import com.kingzcheung.xime.ui.keyboard.HardwareToolbarPosition
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.packHardwareGridRows
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.keyboardBackground
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 12-10 手机竖屏（384dp 窄宽）物理键盘固定到底部回归测试：
 * 1. 长句拼音 `ce shi ce shi ce shi` 在顶行全宽显示，不再切走候选栏 35% 宽度；
 * 2. 首项为长整句 `测失策失策失策是` 时，支持手指横向滑动点选第 2..N 候选，且支持点「⌄」展开自适应多行网格点选任意候选；
 * 3. 打字中「展开屏幕键盘」按钮始终保留可见并可一键点按。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w384dp-h820dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HardwareDockedBottomBarRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun adaptiveGridPackingSpansLongSentencesWithoutClipping() {
        val rows = packHardwareGridRows(listOf(250, 75, 70, 80, 72, 68), columnWidthPx = 90, columns = 4)
        // 首项 250px 在 90px 列宽下跨 3 列，同排还能放 1 个短词（75px 跨 1 列）；其余短词 4 个一排。
        assertEquals(listOf(0 to 3, 1 to 1), rows[0])
        assertEquals(listOf(2 to 1, 3 to 1, 4 to 1, 5 to 1), rows[1])
    }

    @Test fun narrowPhoneDockedBarShowsFullPreeditSelectsOtherCandidatesAndKeepsScreenKeyboardButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        val palette = resolveKeyboardPalette("pure_black", true)
        val glass = FrostedGlassConfig.defaults(true, enabled = true)
        val candidates = listOf("测失策失策失策是", "测试", "侧室", "测视", "策士", "测", "侧", "册", "策", "厕")
        val selected = mutableListOf<Int>()
        var showKeyboardClicks = 0
        var expanded by mutableStateOf(false)

        rule.setContent {
            Box(Modifier.width(384.dp).height(340.dp).background(Color(0xFF101216))) {
                CompositionLocalProvider(
                    LocalKeyboardPalette provides palette,
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
                ) {
                    val visuals = CandidateBarVisuals(
                        palette.background, palette.candidateText, Color.Transparent,
                        palette.accent, palette.selectedText,
                    )
                    HardwareKeyboardToolbar(
                        onShowKeyboard = { showKeyboardClicks++ },
                        onEmoji = {},
                        onClipboard = {},
                        onSwitchLanguage = {},
                        backgroundColor = palette.background,
                        contentColor = palette.candidateText,
                        selectedTextColor = palette.selectedText,
                        accentColor = palette.accent,
                        frostedGlass = glass,
                        surface = {
                            Modifier.keyboardBackground(
                                KeyboardThemes.getRenderingScheme("pure_black").keyboardBackground,
                                true, palette.background, frostedGlass = glass, translucentSurface = true,
                            )
                        },
                        onBoundsChanged = {},
                        position = HardwareToolbarPosition(0.5f, 1f),
                        onPositionChange = {},
                        dockAtEdge = true,
                        positionLocked = true,
                        bottomDocked = true,
                        composing = true,
                        preeditText = "ce shi ce shi ce shi",
                        candidatesExpanded = expanded,
                        bottomCandidateContent = {
                            HardwareCandidateRow(
                                candidates = candidates,
                                comments = emptyList(),
                                highlightIndex = 0,
                                hasPrevPage = false,
                                hasNextPage = true,
                                visuals = visuals,
                                onCandidateSelect = { selected += it },
                                onPrevious = {},
                                onNext = {},
                                showNumberLabels = true,
                                scrollable = true,
                                showPageArrows = false,
                                onExpand = { expanded = true },
                            )
                        },
                        bottomExpandedCandidateContent = { headerLeading, keyboardAction ->
                            HardwareCandidateGrid(
                                candidates = candidates,
                                highlightIndex = 0,
                                visuals = visuals,
                                onCandidateSelect = { expanded = false; selected += it },
                                onCollapse = { expanded = false },
                                showNumberLabels = true,
                                maxGridHeight = 200.dp,
                                hasNextPage = true,
                                onNextPage = {},
                                headerLeading = headerLeading,
                                headerTrailing = keyboardAction,
                            )
                        },
                    )
                }
            }
        }
        rule.waitForIdle()

        val outDir = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let(::File)?.apply { mkdirs() }
        fun shot(name: String) {
            val dir = outDir ?: return
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        // 1. 顶行拼音独立全宽，不再挤在 35% 窄槽里。
        val preeditBounds = rule.onNodeWithTag("hardware-docked-preedit").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val barBounds = rule.onNodeWithTag("hardware-keyboard-toolbar").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("preedit header uses nearly full toolbar width: $preeditBounds vs $barBounds",
            preeditBounds.width >= barBounds.width * 0.85f)

        // 2. 打字中「展开屏幕键盘」图标常驻可见且可一键点击。
        rule.onNodeWithTag("hardware-toolbar-keyboard").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, showKeyboardClicks) }

        shot("docked-phone-collapsed")

        // 3. 首屏已直接露出第 2 个候选（2 测试）可直接点选；横向左滑后还能看到并点选更后面的候选（5 策士）。
        rule.onNodeWithTag("bar-candidate:1").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(1), selected) }
        rule.onNodeWithTag("candidate-scroll-row").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        shot("docked-phone-scrolled")
        rule.onNodeWithTag("bar-candidate:4").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(1, 4), selected) }

        // 4. 点击「⌄」展开自适应多行网格，可看全长整句与全部候选并直接点选非首项候选。
        rule.onNodeWithTag("hardware-candidate-expand").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("hardware-candidate-grid").assertIsDisplayed()
        shot("docked-phone-expanded")
        rule.onNodeWithTag("hardware-grid-candidate:2").assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(listOf(1, 4, 2), selected)
            assertEquals(false, expanded)
        }
    }

    @Test fun floatingToolbarCollapsesShortExpandsAndCommitsCustomSymbols() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(context)
        KeyboardThemes.initFromConfig(context)
        val palette = resolveKeyboardPalette("soft_blue", false)
        val glass = FrostedGlassConfig.defaults(false, enabled = false)
        var toolbarExpanded by mutableStateOf(false)
        var fullWidthPunct by mutableStateOf(true)
        val committedSymbols = mutableListOf<String>()

        rule.setContent {
            Box(Modifier.width(560.dp).height(180.dp).background(Color(0xFFE8EEF5))) {
                CompositionLocalProvider(
                    LocalKeyboardPalette provides palette,
                    LocalKeyboardInputPreferences provides KeyboardInputPreferences(frostedGlass = glass),
                ) {
                    HardwareKeyboardToolbar(
                        onShowKeyboard = {},
                        onEmoji = {},
                        onClipboard = {},
                        onVoice = {},
                        onHandwriting = {},
                        onSwitchLanguage = {},
                        onTogglePunctuation = { fullWidthPunct = !fullWidthPunct },
                        fullWidthPunctuation = fullWidthPunct,
                        punctuationEnabled = true,
                        onOpenSettings = {},
                        customSymbols = listOf("、", "「」", "·"),
                        symbolsInCollapsed = false,
                        onCommitSymbol = { committedSymbols += it },
                        toolbarExpanded = toolbarExpanded,
                        onToggleExpanded = { toolbarExpanded = !toolbarExpanded },
                        backgroundColor = palette.background,
                        contentColor = palette.candidateText,
                        selectedTextColor = palette.selectedText,
                        accentColor = palette.accent,
                        frostedGlass = glass,
                        onBoundsChanged = {},
                        position = HardwareToolbarPosition(0.5f, 1f),
                        onPositionChange = {},
                        dockAtEdge = true,
                        bottomDocked = true,
                        composing = false,
                    )
                }
            }
        }
        rule.waitForIdle()

        val outDir = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let(::File)?.apply { mkdirs() }
        fun shot(name: String) {
            val dir = outDir ?: return
            val root = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        // 1. 贴底空闲且收起时：不再铺成 720dp 空长条，而是紧凑短胶囊（148dp）。
        val density = rule.density.density
        val collapsedBounds = rule.onNodeWithTag("hardware-keyboard-toolbar").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val collapsedWidthDp = collapsedBounds.width / density
        assertTrue("collapsed capsule should be compact (~148dp), actual=${collapsedWidthDp}dp", collapsedWidthDp in 130f..165f)
        shot("toolbar-capsule-collapsed")

        // 2. 点击「⋯」展开工具栏：显示中英文标点切换键、自定义快捷符号与其余工具按钮。
        rule.onNodeWithTag("hardware-toolbar-expand").assertIsDisplayed().performClick()
        rule.waitForIdle()
        val expandedBounds = rule.onNodeWithTag("hardware-keyboard-toolbar").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expandedWidthDp = expandedBounds.width / density
        assertTrue("expanded capsule should widen to fit tools & custom symbols, actual=${expandedWidthDp}dp", expandedWidthDp > 360f)
        shot("toolbar-capsule-expanded")

        // 3. 点击自定义符号直接触发上屏，点击标点切换键切换全半角，点击「‹」收起回短胶囊。
        rule.onNodeWithTag("hardware-toolbar-symbol:「」").assertIsDisplayed().performClick()
        rule.onNodeWithTag("hardware-toolbar-symbol:、").assertIsDisplayed().performClick()
        rule.onNodeWithTag("hardware-toolbar-punctuation").assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(listOf("「」", "、"), committedSymbols)
            assertEquals(false, fullWidthPunct)
        }
        shot("toolbar-capsule-expanded-halfwidth")

        rule.onNodeWithTag("hardware-toolbar-collapse").assertIsDisplayed().performClick()
        rule.waitForIdle()
        val recollapsedWidthDp = rule.onNodeWithTag("hardware-keyboard-toolbar").fetchSemanticsNode().boundsInRoot.width / density
        assertTrue("re-collapsed capsule returns to ~148dp, actual=${recollapsedWidthDp}dp", recollapsedWidthDp in 130f..165f)
    }
}
