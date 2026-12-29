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
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.FrostedGlassConfig
import com.kingzcheung.xime.settings.HardwareCandidateMode
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.ForgetLearningConfirm
import com.kingzcheung.xime.ui.keyboard.HardwareKeyboardCandidateBar
import com.kingzcheung.xime.ui.keyboard.HardwareKeyboardToolbar
import com.kingzcheung.xime.ui.keyboard.HardwareToolbarPosition
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.XimeTheme
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 物理键盘完整交互与 DeX 解耦布局原生渲染回归测试：
 * 覆盖辅助码/声调在「编码显示在输入框」下的可见性、DeX 无光标回退与候选窗独立拖动、
 * 固定顶部与联想词统一同窗、长按候选操作菜单（含长句拆词重选）及内联撤销/即时组句反馈。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HardwareKeyboardSystemRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun saveScreenshot(name: String) {
        val raw = System.getProperty("cyime.screenshotDir")?.takeIf { it.isNotBlank() }
            ?: System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }
            ?: return
        val dir = File(raw).apply { mkdirs() }
        val root = rule.activity.window.decorView
        if (root.width <= 0 || root.height <= 0) return
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { root.draw(android.graphics.Canvas(bitmap)) }
        File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `inline code mode still shows active tone aux label and decoupled DeX window can be dragged`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppFonts.initialize(context as android.app.Application)
        KeyboardThemes.initFromConfig(context)
        val palette = resolveKeyboardPalette("pure_black", true)
        val glass = FrostedGlassConfig.defaults(true, enabled = false)

        var showPreedit by mutableStateOf(false)
        var auxLabel by mutableStateOf("辅 ˇ")
        var candidateMode by mutableStateOf(HardwareCandidateMode.FOLLOW_CURSOR)
        var floatPos by mutableStateOf(HardwareToolbarPosition(0.18f, 0.24f))
        var candidates by mutableStateOf(listOf("测失策失策失策是", "测试", "侧室", "测视", "策士"))
        var longPressedIdx by mutableStateOf<Int?>(null)
        var forgetNotice by mutableStateOf<String?>(null)
        var canUndo by mutableStateOf(false)
        var undoCount = 0
        var reselectedPart by mutableStateOf<Int?>(null)

        rule.setContent {
            XimeTheme(darkTheme = true, themeId = "pure_black") {
                Box(Modifier.width(960.dp).height(540.dp).background(Color(0xFF141820))) {
                    CompositionLocalProvider(
                        LocalKeyboardPalette provides palette,
                        LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                            frostedGlass = glass,
                            inputTextLocation = if (showPreedit) SettingsPreferences.INPUT_TEXT_CANDIDATE_BAR
                                else SettingsPreferences.INPUT_TEXT_INPUT_BOX,
                        ),
                    ) {
                        HardwareKeyboardCandidateBar(
                            inputSessionId = 1L,
                            inputText = "ceshiceshiceshi",
                            preeditText = "ce shi ce shi ce shi",
                            auxCodeLabel = auxLabel,
                            showPreedit = showPreedit,
                            candidates = candidates,
                            hasNextPage = true,
                            hasPrevPage = false,
                            cursorAnchor = null, // 模拟三星笔记 / DeX 无 CursorAnchorInfo
                            highlightIndex = 0,
                            cardBackgroundColor = palette.background,
                            candidateTextColor = palette.candidateText,
                            activeColor = palette.accent,
                            selectedTextColor = palette.selectedText,
                            preeditBackgroundColor = palette.key,
                            candidateMode = candidateMode,
                            floatingPosition = floatPos,
                            onFloatingPositionChange = { floatPos = it },
                            onCandidateLongPress = { longPressedIdx = it },
                            forgetNotice = forgetNotice,
                            onUndoForget = if (canUndo) ({ undoCount++; forgetNotice = null }) else null,
                        )
                        // 工具栏停在右下角，不应把候选窗拖到底部
                        HardwareKeyboardToolbar(
                            onShowKeyboard = {},
                            onEmoji = {},
                            onClipboard = {},
                            onSwitchLanguage = {},
                            backgroundColor = palette.background,
                            contentColor = palette.candidateText,
                            selectedTextColor = palette.selectedText,
                            accentColor = palette.accent,
                            onBoundsChanged = {},
                            position = HardwareToolbarPosition(0.5f, 1f),
                            onPositionChange = {},
                            dockAtEdge = true,
                            bottomDocked = false,
                            toolbarExpanded = false,
                            onToggleExpanded = {},
                        )
                        if (longPressedIdx == 0) {
                            ForgetLearningConfirm(
                                word = candidates[0],
                                message = null,
                                modifier = Modifier.fillMaxSize(),
                                onCancel = { longPressedIdx = null },
                                onConfirm = {
                                    longPressedIdx = null
                                    forgetNotice = "「${candidates[0]}」为即时组句（无个人词频），可按数字或长按拆词分段重选"
                                    canUndo = false
                                },
                                pinned = false,
                                parts = listOf("测失", "策失", "策失", "策是"),
                                onPart = { idx ->
                                    reselectedPart = idx
                                    longPressedIdx = null
                                },
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        // 1. 即使 showPreedit=false（「编码位置 → 显示在输入框」），声调筛选标签 `辅 ˇ` 依然清晰显示，且候选窗不在底部
        rule.onNodeWithTag("hardware-preedit-card").assertIsDisplayed()
        rule.onNodeWithText("辅 ˇ").assertIsDisplayed()
        val initialCardBounds = rule.onNodeWithTag("hardware-candidate-card").fetchSemanticsNode().boundsInRoot
        val toolbarBounds = rule.onNodeWithTag("hardware-keyboard-toolbar").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Candidate window (${initialCardBounds.bottom}) must stay decoupled above bottom toolbar (${toolbarBounds.top})",
            initialCardBounds.bottom < toolbarBounds.top - 80f,
        )
        saveScreenshot("hw_system_01_inline_code_with_tone_aux.png")

        // 2. 直接拖动候选窗：更新独立记忆位置 floatPos，工具栏位置毫不受影响
        val beforePos = floatPos
        rule.onNodeWithTag("hardware-candidate-card").performTouchInput {
            down(center)
            moveBy(Offset(180f, 110f))
            up()
        }
        rule.waitForIdle()
        assertTrue("Dragging candidate window must persist new xFraction", floatPos.xFraction > beforePos.xFraction)
        assertTrue("Dragging candidate window must persist new yFraction", floatPos.yFraction > beforePos.yFraction)
        saveScreenshot("hw_system_02_dex_free_float_decoupled_from_toolbar.png")

        // 3. 切换为「固定顶部」并展示联想词：联想词与组词候选共用同一顶部候选窗
        auxLabel = ""
        candidateMode = HardwareCandidateMode.FIXED_TOP
        candidates = listOf("大家", "朋友们", "同学们", "老师")
        rule.waitForIdle()
        val topBounds = rule.onNodeWithTag("hardware-candidate-card").fetchSemanticsNode().boundsInRoot
        assertTrue("FIXED_TOP candidate window must sit at top of viewport: top=${topBounds.top}", topBounds.top < 40f)
        saveScreenshot("hw_system_03_dex_fixed_top_and_association_unified.png")

        // 4. 长按长句候选：打开候选词操作菜单（含固定首位、忘记与长句拆词重选按钮）
        candidateMode = HardwareCandidateMode.FREE_FLOAT
        showPreedit = true
        candidates = listOf("测失策失策失策是", "测试", "侧室", "测视")
        rule.waitForIdle()
        rule.onNodeWithTag("bar-candidate:0").performTouchInput { longClick() }
        rule.waitForIdle()
        rule.onNodeWithTag("forget-learning-confirm").assertIsDisplayed()
        rule.onNodeWithText("固定首位").assertIsDisplayed()
        rule.onNodeWithText("忘记").assertIsDisplayed()
        saveScreenshot("hw_system_04_longpress_candidate_action_menu.png")

        // 点选拆词芯片可分段重选
        rule.onNodeWithTag("forget-learning-confirm-part-1").performClick()
        rule.waitForIdle()
        assertEquals(1, reselectedPart)

        // 5. 可撤销的删词内联提示条（带「撤销」按钮）
        forgetNotice = "已忘记「测失策失」，以后再选会重新学习"
        canUndo = true
        rule.waitForIdle()
        rule.onNodeWithTag("hardware-forget-undo").assertIsDisplayed()
        rule.onNodeWithTag("hardware-forget-undo-action").assertIsDisplayed()
        saveScreenshot("hw_system_05_inline_forget_undo_banner.png")
        rule.onNodeWithTag("hardware-forget-undo-action").performClick()
        rule.waitForIdle()
        assertEquals(1, undoCount)

        // 6. 即时动态组句无个人词频反馈：显示明确指引且不出现无效「撤销」按钮
        forgetNotice = "「测失策失策失策是」为即时组句（无个人词频），可按数字或长按拆词分段重选"
        canUndo = false
        rule.waitForIdle()
        rule.onNodeWithTag("hardware-forget-undo").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("撤销").fetchSemanticsNodes().isEmpty())
        saveScreenshot("hw_system_06_dynamic_sentence_feedback_no_undo.png")
    }
}
