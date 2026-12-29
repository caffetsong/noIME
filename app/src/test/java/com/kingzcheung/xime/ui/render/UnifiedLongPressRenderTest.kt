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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.CommonSymbolKeyboardLayout
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardLayout
import com.kingzcheung.xime.ui.keyboard.KeyLongPressCatalog
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardExplicitWidth
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.NumberKeyboardLayout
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 全键盘统一长按交互与三层视觉（键盘压暗遮罩 + 50dp 抬升胶囊 + 主题强调色实心圆盘）端到端测试与原生渲染校核。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h520dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnifiedLongPressRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun restoreClock() {
        rule.mainClock.autoAdvance = true
    }

    private fun initApp(): Application = ApplicationProvider.getApplicationContext<Application>().also { app ->
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
    }

    /** 将主窗口与非触摸浮窗（[SwipeBubbleOverlay] Popup）按真实屏幕坐标合成为完整截图。 */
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

    private fun avgLuma(bmp: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Double {
        var sum = 0.0
        var count = 0
        for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(bmp.height)) {
            for (x in left.coerceAtLeast(0) until right.coerceAtMost(bmp.width)) {
                val c = bmp.getPixel(x, y)
                sum += 0.299 * android.graphics.Color.red(c) +
                    0.587 * android.graphics.Color.green(c) +
                    0.114 * android.graphics.Color.blue(c)
                count++
            }
        }
        return if (count == 0) 0.0 else sum / count
    }

    private fun holdUntilSettled(node: androidx.compose.ui.test.SemanticsNodeInteraction) {
        node.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(340L)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(260L)
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }

    @Test fun mainKeyboardDigitAndPunctuationLongPressRenderAndCommit() {
        val app = initApp()
        KeysConfigHelper.setActiveKeyboardSchema("rime_ice")
        val vm = KeyboardViewModel(app)
        val committed = mutableListOf<String>()
        var dark by mutableStateOf(true)
        var themeId by mutableStateOf("ocean_blue")

        rule.setContent {
            val palette = resolveKeyboardPalette(themeId, dark)
            CompositionLocalProvider(
                LocalKeyboardExplicitWidth provides true,
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                    numberRow = true,
                    syllableSplitKey = true,
                    symbolLongPressSeconds = 0.3f,
                ),
            ) {
                MaterialTheme {
                    Column(
                        Modifier
                            .requiredSize(412.dp, 420.dp)
                            .background(if (dark) Color(0xFF111318) else Color(0xFFEFF2F7))
                    ) {
                        // 顶部留出胶囊上浮空间，与真实输入框底部对齐。
                        Spacer(Modifier.fillMaxWidth().height(92.dp))
                        Box(Modifier.requiredSize(412.dp, 310.dp).background(palette.background)) {
                            KeyboardLayout(
                                onKeyPress = { committed += it },
                                viewModel = vm,
                                callbacks = KeyboardCallbacks(
                                    onKeyPress = { _, _ -> },
                                    onCandidateSelect = {},
                                    onCommitText = { committed += it },
                                    onCommitExactText = { committed += it },
                                ),
                                uiState = KeyboardUiState(
                                    currentSchemaId = "rime_ice",
                                    themeId = themeId,
                                    isDarkTheme = dark,
                                ),
                                isAsciiMode = false,
                                modifier = Modifier.requiredSize(412.dp, 310.dp),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        val idleDark = captureAllWindows("00_idle_dark")
        val keyQBounds = rule.onNodeWithTag("qwerty-key:q", true).fetchSemanticsNode().boundsInRoot
        val idleKeyQLuma = avgLuma(
            idleDark,
            keyQBounds.left.toInt() + 10,
            keyQBounds.top.toInt() + 10,
            keyQBounds.right.toInt() - 10,
            keyQBounds.bottom.toInt() - 10,
        )

        val cellPx = with(rule.density) { 34.dp.toPx() }
        val key3 = rule.onNodeWithTag("number-row-key:2", true)

        // 1) 深色模式长按 3：验证键盘压暗遮罩生效、弹出 ⅗ [³] ¾ ⅜，右滑一格切到 [¾] 并提交 ¾。
        rule.mainClock.autoAdvance = false
        holdUntilSettled(key3)
        rule.onNodeWithTag("key-choice-popup", true).assertExists()
        val held3Dark = captureAllWindows("01_dark_digit3_held")
        val dimmedKeyQLuma = avgLuma(
            held3Dark,
            keyQBounds.left.toInt() + 10,
            keyQBounds.top.toInt() + 10,
            keyQBounds.right.toInt() - 10,
            keyQBounds.bottom.toInt() - 10,
        )
        assertTrue("长按胶囊弹出期间下层键帽应压暗 ($dimmedKeyQLuma >= $idleKeyQLuma)", dimmedKeyQLuma < idleKeyQLuma - 4.0)

        key3.performTouchInput { moveTo(center + Offset(cellPx, 0f)) }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(240L)
        captureAllWindows("02_dark_digit3_slid_3_4")
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("¾"), committed)

        // 2) 深色模式长按 1（10 项全屏宽）与底排句号键（收口 D25）。
        committed.clear()
        val key1 = rule.onNodeWithTag("number-row-key:0", true)
        rule.mainClock.autoAdvance = false
        holdUntilSettled(key1)
        captureAllWindows("03_dark_digit1_all_fractions")
        key1.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("¹"), committed)

        committed.clear()
        val periodKey = rule.onNodeWithTag("qwerty-period-key", true)
        rule.mainClock.autoAdvance = false
        holdUntilSettled(periodKey)
        rule.onNodeWithTag("key-choice-popup", true).assertExists()
        captureAllWindows("04_dark_period_strip")
        // 左滑 1 格选中最高频问号「？」
        periodKey.performTouchInput { moveTo(center + Offset(-cellPx, 0f)) }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(240L)
        periodKey.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("？"), committed)

        // 3) 浅色模式渲染核验：白底胶囊 + 实心主题蓝圆盘 + 浅灰压暗遮罩。
        committed.clear()
        rule.runOnIdle { dark = false }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        holdUntilSettled(key3)
        captureAllWindows("05_light_digit3_held")
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("³"), committed)
    }

    @Test fun numberPadAndCommonSymbolPadShareUnifiedLongPress() {
        initApp()
        val committed = mutableListOf<String>()
        var showSymbols by mutableStateOf(false)
        val palette = resolveKeyboardPalette("ocean_blue", dark = true)
        assertTrue(palette.accent.luminance() > 0.05f)

        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardExplicitWidth provides true,
                LocalKeyboardPalette provides palette,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(symbolLongPressSeconds = 0.3f),
            ) {
                MaterialTheme {
                    Column(Modifier.requiredSize(412.dp, 380.dp).background(Color(0xFF111318))) {
                        Spacer(Modifier.fillMaxWidth().height(92.dp))
                        Box(Modifier.requiredSize(412.dp, 268.dp).background(palette.background)) {
                            if (!showSymbols) {
                                NumberKeyboardLayout(
                                    onKeyPress = { committed += it },
                                    keyBackgroundColor = palette.key,
                                    keyTextColor = palette.text,
                                    specialKeyBackgroundColor = palette.function,
                                    specialKeyTextColor = palette.functionText,
                                    keyboardBackgroundColor = palette.background,
                                    modifier = Modifier.requiredSize(412.dp, 268.dp),
                                )
                            } else {
                                CommonSymbolKeyboardLayout(
                                    onKeyPress = { committed += it },
                                    isAsciiMode = false,
                                    keyBackgroundColor = palette.key,
                                    keyTextColor = palette.text,
                                    specialKeyBackgroundColor = palette.function,
                                    specialKeyTextColor = palette.functionText,
                                    keyboardBackgroundColor = palette.background,
                                    modifier = Modifier.requiredSize(412.dp, 268.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()

        val cellPx = with(rule.density) { 34.dp.toPx() }

        // 123 数字键盘：长按 3 → ³，长按 0 右滑 1 格 → ↉。
        val num3 = rule.onNodeWithTag("number-digit:3", true)
        rule.mainClock.autoAdvance = false
        holdUntilSettled(num3)
        rule.onNodeWithTag("key-choice-popup", true).assertExists()
        captureAllWindows("06_dark_number_pad_3")
        num3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)

        val num0 = rule.onNodeWithTag("number-zero", true)
        holdUntilSettled(num0)
        num0.performTouchInput { moveTo(center + Offset(cellPx, 0f)) }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(220L)
        num0.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("³", "↉"), committed)

        // !@# 常用符号键盘：数字键和数字行同一张表，长按 3 → ³；别的符号键长按不弹菜单（同 1.16.11）。
        committed.clear()
        rule.runOnIdle { showSymbols = true }
        rule.waitForIdle()

        val sym3 = rule.onNodeWithTag("common-symbol:3", true)
        rule.mainClock.autoAdvance = false
        holdUntilSettled(sym3)
        rule.onNodeWithTag("key-choice-popup", true).assertExists()
        sym3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("³"), committed)
        for (symbol in listOf("＄", "$", "@", "＃", "（", "？", "，", "。", "“", "*"))
            assertNull("常用符号页 $symbol 长按不该弹菜单", KeyLongPressCatalog.commonSymbolMenu(symbol, false, 3, 10))
    }
}
