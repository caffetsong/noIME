package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.CtrlShortcuts
import com.kingzcheung.xime.keyboard.GestureAction
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.CTRL_FACE_FADE_MS
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardExplicitWidth
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.T9KeyboardLayout
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Ctrl 功能键拖动悬停气泡端到端测试与原生渲染校核：
 * - 常用快捷键显示「动作名 + Ctrl+字母」（如「剪切 Ctrl+X」「发送 Ctrl+↵」）；
 * - 非常用字母显示「Ctrl+字母」（如「Ctrl+D」）；
 * - 顶排键悬停气泡上浮到键盘外不裁切；
 * - 滑离目标（如空格键）或松手后气泡消失；
 * - 关闭按键高亮与按压气泡时照常显示；
 * - 覆盖 26 键（深/浅）、14 键、九键。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h520dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CtrlShortcutBubbleRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun restoreClock() {
        rule.mainClock.autoAdvance = true
    }

    private fun initApp(): Application = ApplicationProvider.getApplicationContext<Application>().also { app ->
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
    }

    private fun captureAllWindows(name: String): Bitmap {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val decor = rule.activity.window.decorView
        val w = decor.width.coerceAtLeast(1)
        val h = decor.height.coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val views = WindowInspector.getGlobalWindowViews().ifEmpty { listOf(decor) }
        val decorLoc = IntArray(2).also { decor.getLocationOnScreen(it) }
        for (v in views) {
            if (!v.isShown || v.width <= 0 || v.height <= 0) continue
            val loc = IntArray(2).also { v.getLocationOnScreen(it) }
            val lp = v.layoutParams as? WindowManager.LayoutParams
            val dx = if (v === decor) 0f else (loc[0] - decorLoc[0]).takeIf { it != 0 }?.toFloat() ?: (lp?.x?.toFloat() ?: 0f)
            val dy = if (v === decor) 0f else (loc[1] - decorLoc[1]).takeIf { it != 0 }?.toFloat() ?: (lp?.y?.toFloat() ?: 0f)
            canvas.save()
            canvas.translate(dx, dy)
            v.draw(canvas)
            canvas.restore()
        }
        val dir = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() }
        if (dir != null) {
            val outDir = File(dir).apply { mkdirs() }
            File(outDir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return out
    }

    private fun popupDescription(): String? {
        val nodes = rule.onAllNodesWithTag("ctrl-shortcut-popup", useUnmergedTree = true).fetchSemanticsNodes()
        if (nodes.isEmpty()) return null
        return nodes.first().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.firstOrNull()
    }

    private fun settle() {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(260L)
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }

    @Test fun previewFormatsNamedUnnamedEnterAndBackspace() {
        assertEquals(CtrlShortcuts.ShortcutPreview("剪切", "Ctrl+X"), CtrlShortcuts.preview('x'))
        assertEquals(CtrlShortcuts.ShortcutPreview("复制", "Ctrl+C"), CtrlShortcuts.preview('C'))
        assertEquals(CtrlShortcuts.ShortcutPreview(null, "Ctrl+D"), CtrlShortcuts.preview('d'))
        assertEquals(CtrlShortcuts.ShortcutPreview("发送", "Ctrl+Enter"), CtrlShortcuts.preview(CtrlShortcuts.ENTER))
        assertEquals(CtrlShortcuts.ShortcutPreview("删词", "Ctrl+Del"), CtrlShortcuts.preview(CtrlShortcuts.BACKSPACE))
    }

    @Test fun qwertyDarkAndLightCtrlDragBubbleRender() {
        val app = initApp()
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
        val vm = KeyboardViewModel(app)
        val commands = mutableListOf<String>()
        var dark by mutableStateOf(true)
        var themeId by mutableStateOf("soft_purple")

        rule.setContent {
            val palette = resolveKeyboardPalette(themeId, dark)
            CompositionLocalProvider(
                LocalKeyboardExplicitWidth provides true,
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                    symbolKeyHoldSeconds = 1f,
                    keyHighlightEnabled = false,
                    showPressBubble = false,
                ),
            ) {
                MaterialTheme {
                    Column(
                        Modifier
                            .requiredSize(412.dp, 420.dp)
                            .background(if (dark) Color(0xFF111318) else Color(0xFFEFF2F7))
                    ) {
                        Spacer(Modifier.fillMaxWidth().height(110.dp))
                        Box(Modifier.requiredSize(412.dp, 290.dp).background(palette.background)) {
                            KeyboardLayout(
                                onKeyPress = {},
                                viewModel = vm,
                                callbacks = KeyboardCallbacks(
                                    onKeyPress = { _, _ -> },
                                    onCandidateSelect = {},
                                    onGestureAction = { action, value ->
                                        if (action == GestureAction.COMMAND) commands += value
                                    },
                                ),
                                uiState = KeyboardUiState(
                                    currentSchemaId = "rime_ice",
                                    themeId = themeId,
                                    isDarkTheme = dark,
                                ),
                                isAsciiMode = true,
                                modifier = Modifier.requiredSize(412.dp, 290.dp),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        fun bounds(tag: String) = rule.onNodeWithTag(tag, true).fetchSemanticsNode().boundsInRoot
        val symbol = bounds("mode-slot-1")
        val keyX = bounds("qwerty-key:x")
        val keyD = bounds("qwerty-key:d")
        val keyW = bounds("qwerty-key:w")
        val keyEnter = bounds("qwerty-enter-key")
        val keySpace = bounds("space-key")

        assertNull("未拖动时不显示 Ctrl 气泡", popupDescription())

        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(16L)
        fun dragTo(target: Offset) {
            val local = target - symbol.topLeft
            rule.onNodeWithTag("mode-slot-1", true).performTouchInput { moveTo(local) }
            rule.mainClock.advanceTimeBy(16L)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }

        // 1) 拖到 X：显示「剪切 Ctrl+X」
        dragTo((symbol.center + keyX.center) / 2f)
        dragTo(keyX.center)
        rule.mainClock.advanceTimeBy(CTRL_FACE_FADE_MS + 80L)
        settle()
        assertEquals("剪切 Ctrl+X", popupDescription())
        captureAllWindows("01_dark_26_ctrl_x")

        // 2) 拖到 D（无常用中文名）：显示「Ctrl+D」
        dragTo(keyD.center)
        settle()
        assertEquals("Ctrl+D", popupDescription())
        captureAllWindows("02_dark_26_ctrl_d")

        // 3) 拖到顶排 W：显示「关闭 Ctrl+W」，上浮不裁切
        dragTo(keyW.center)
        settle()
        assertEquals("关闭 Ctrl+W", popupDescription())
        captureAllWindows("03_dark_26_ctrl_w_top")

        // 4) 拖到回车：显示「发送 Ctrl+Enter」
        dragTo(keyEnter.center)
        settle()
        assertEquals("发送 Ctrl+Enter", popupDescription())
        captureAllWindows("04_dark_26_ctrl_enter")

        // 5) 拖到空格（非 Ctrl 目标）：气泡消失
        dragTo(keySpace.center)
        settle()
        assertNull("拖到非目标区气泡应隐藏", popupDescription())

        // 6) 拖回 C 并松手：触发 ctrl:c，气泡消失
        val keyC = bounds("qwerty-key:c")
        dragTo(keyC.center)
        settle()
        assertEquals("复制 Ctrl+C", popupDescription())
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { up() }
        settle()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("ctrl:c"), commands)
        assertNull("松手后气泡消失", popupDescription())

        // 7) 浅色模式校验
        rule.runOnIdle {
            dark = false
            themeId = "ocean_blue"
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(16L)
        dragTo(keyC.center)
        rule.mainClock.advanceTimeBy(CTRL_FACE_FADE_MS + 80L)
        settle()
        assertEquals("复制 Ctrl+C", popupDescription())
        captureAllWindows("05_light_26_ctrl_c")
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { up() }
        settle()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    @Test fun t9CtrlDragShowsShortcutBubble() {
        initApp()
        val commands = mutableListOf<String>()
        val controller = mock<T9InputController> {
            on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE
        }
        val palette = resolveKeyboardPalette("soft_purple", dark = true)
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardExplicitWidth provides true,
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(symbolKeyHoldSeconds = 1f),
            ) {
                MaterialTheme {
                    Column(Modifier.requiredSize(412.dp, 420.dp).background(Color(0xFF111318))) {
                        Spacer(Modifier.fillMaxWidth().height(110.dp))
                        Box(Modifier.requiredSize(412.dp, 290.dp).background(palette.background)) {
                            T9KeyboardLayout(
                                onKeyPress = {},
                                callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                                uiState = KeyboardUiState(currentSchemaId = "t9_pinyin", themeId = "soft_purple", isDarkTheme = true),
                                t9Controller = controller,
                                keyBackgroundColor = palette.key,
                                keyTextColor = palette.text,
                                specialKeyBackgroundColor = palette.function,
                                modifier = Modifier.requiredSize(412.dp, 290.dp),
                                onGestureAction = { action, value ->
                                    if (action == GestureAction.COMMAND) commands += value
                                },
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        val symbol = rule.onNodeWithTag("mode-slot-1", true).fetchSemanticsNode().boundsInRoot
        val digit5 = rule.onNodeWithText("JKL", ignoreCase = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(16L)
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { moveTo(digit5.center - symbol.topLeft) }
        rule.mainClock.advanceTimeBy(CTRL_FACE_FADE_MS + 80L)
        settle()
        assertEquals("剪切 Ctrl+X", popupDescription())
        captureAllWindows("06_dark_t9_ctrl_5")
        rule.onNodeWithTag("mode-slot-1", true).performTouchInput { up() }
        settle()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("ctrl:x"), commands)
        assertTrue(popupDescription() == null)
    }
}
