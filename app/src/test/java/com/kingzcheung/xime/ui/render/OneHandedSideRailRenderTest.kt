package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.keyboard.FloatingKeyboardContainer
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OneHandedSideRailRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun savePng(name: String, bitmap: Bitmap) {
        val dir = System.getenv("CYIME_RENDER_OUT")?.takeIf { it.isNotBlank() } ?: return
        val outDir = File(dir).apply { mkdirs() }
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderContainer(
        hostWidthDp: Int,
        cardWidthDp: Int,
        offsetXDp: Int,
        sidesFilled: Boolean,
        dark: Boolean,
        onSwitch: () -> Unit = {},
        onExpand: () -> Unit = {},
        onResize: () -> Unit = {},
        onBounds: (List<AndroidRect>) -> Unit = {},
    ) {
        val palette = resolveKeyboardPalette("pure_black", dark)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    Box(
                        modifier = Modifier
                            .width(hostWidthDp.dp)
                            .height(290.dp)
                            .background(if (dark) Color(0xFF141824) else Color(0xFFF3F5FA))
                            .testTag("render-root"),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        FloatingKeyboardContainer(
                            isFloatingMode = false,
                            scaleFactor = 1f,
                            offsetX = 0,
                            offsetY = 0,
                            contentHeightDp = 290,
                            backgroundColor = palette.background,
                            onDrag = { _, _ -> },
                            onDragEnd = {},
                            fixedWidthDp = cardWidthDp,
                            fixedOffsetX = offsetXDp,
                            resolvedWidthDp = cardWidthDp,
                            sidesFilled = sidesFilled,
                            onOneHandedSwitchSide = onSwitch,
                            onOneHandedExpand = onExpand,
                            onOneHandedResize = onResize,
                            onSideControlsPositioned = onBounds,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(palette.background),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("CyIME Keyboard", color = palette.text)
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun rightDockedDarkFilledShowsLeftRailAndHandlesClicks() {
        var switches = 0
        var expands = 0
        var resizes = 0
        var reportedBounds: List<AndroidRect> = emptyList()
        renderContainer(
            hostWidthDp = 411,
            cardWidthDp = 335,
            offsetXDp = 38,
            sidesFilled = true,
            dark = true,
            onSwitch = { switches++ },
            onExpand = { expands++ },
            onResize = { resizes++ },
            onBounds = { reportedBounds = it },
        )

        rule.onNodeWithTag("one-handed-side-rail").assertExists()
        rule.onNodeWithTag("one-handed-switch-side").assertExists().performClick()
        rule.onNodeWithTag("one-handed-expand").assertExists().performClick()
        rule.onNodeWithTag("one-handed-resize").assertExists().performClick()
        rule.runOnIdle {
            assertEquals(1, switches)
            assertEquals(1, expands)
            assertEquals(1, resizes)
            assertEquals(3, reportedBounds.size)
            assertTrue(reportedBounds.all { it.width() > 0 && it.height() > 0 })
        }
        val bmp = rule.onNodeWithTag("render-root").fetchSemanticsNode().let {
            val view = rule.activity.window.decorView
            val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b)
            view.draw(c)
            b
        }
        savePng("right-docked-dark-filled", bmp)
    }

    @Test fun leftDockedLightHollowShowsRightRail() {
        var reportedBounds: List<AndroidRect> = emptyList()
        renderContainer(
            hostWidthDp = 411,
            cardWidthDp = 335,
            offsetXDp = -38,
            sidesFilled = false,
            dark = false,
            onBounds = { reportedBounds = it },
        )
        rule.onNodeWithTag("one-handed-side-rail").assertExists()
        rule.runOnIdle { assertEquals(3, reportedBounds.size) }
        val view = rule.activity.window.decorView
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(b))
        savePng("left-docked-light-hollow", b)
    }

    @Config(qualifiers = "w1000dp-h640dp-land-mdpi")
    @Test fun wideHostLeavesEmptySideForPassthroughWithoutRail() {
        val reportedCount = mutableIntStateOf(-1)
        renderContainer(
            hostWidthDp = 960,
            cardWidthDp = 440,
            offsetXDp = 260,
            sidesFilled = false,
            dark = true,
            onBounds = { reportedCount.intValue = it.size },
        )
        rule.onAllNodesWithTag("one-handed-side-rail").assertCountEquals(0)
        rule.runOnIdle { assertEquals(0, reportedCount.intValue) }
    }

    @Test fun switchingSidesAndExpandingAnimatesSmoothlyAndUpdatesRail() {
        val palette = resolveKeyboardPalette("pure_black", true)
        var cardWidth by mutableIntStateOf(335)
        var offsetX by mutableIntStateOf(38)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    Box(
                        modifier = Modifier
                            .width(411.dp)
                            .height(290.dp)
                            .background(Color(0xFF141824))
                            .testTag("render-root"),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        FloatingKeyboardContainer(
                            isFloatingMode = false,
                            scaleFactor = 1f,
                            offsetX = 0,
                            offsetY = 0,
                            contentHeightDp = 290,
                            backgroundColor = palette.background,
                            onDrag = { _, _ -> },
                            onDragEnd = {},
                            fixedWidthDp = cardWidth,
                            fixedOffsetX = offsetX,
                            resolvedWidthDp = cardWidth,
                            sidesFilled = false,
                            onOneHandedSwitchSide = { offsetX = -offsetX },
                            onOneHandedExpand = { cardWidth = 411; offsetX = 0 },
                            onOneHandedResize = {},
                        ) {
                            Box(Modifier.fillMaxSize()) { Text("CyIME") }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("one-handed-switch-side").assertExists().performClick()
        rule.waitForIdle()
        assertEquals(-38, offsetX)
        rule.onNodeWithTag("one-handed-expand").assertExists().performClick()
        rule.waitForIdle()
        assertEquals(411, cardWidth)
        rule.onAllNodesWithTag("one-handed-side-rail").assertCountEquals(0)
    }

    @Test fun zeroWidthFirstFrameDoesNotCrashAndRecoversCleanlyOnRealWidth() {
        val palette = resolveKeyboardPalette("pure_black", true)
        var hostWidth by mutableIntStateOf(0)
        var hostHeight by mutableIntStateOf(0)
        var floating by androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    Box(
                        modifier = Modifier
                            .width(hostWidth.dp)
                            .height(hostHeight.dp)
                            .background(Color(0xFF141824))
                            .testTag("zero-width-root"),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        FloatingKeyboardContainer(
                            isFloatingMode = floating,
                            scaleFactor = 1f,
                            offsetX = 0,
                            offsetY = 0,
                            contentHeightDp = 290,
                            backgroundColor = palette.background,
                            onDrag = { _, _ -> },
                            onDragEnd = {},
                            fixedWidthDp = 335,
                            fixedOffsetX = 38,
                            resolvedWidthDp = 335,
                            sidesFilled = false,
                            onOneHandedSwitchSide = {},
                            onOneHandedExpand = {},
                            onOneHandedResize = {},
                        ) {
                            Box(Modifier.fillMaxSize()) { Text("CyIME") }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        // 0dp 首帧不得触发 Dp.coerceIn(1.dp, 0.dp) 崩溃，也不应误出单手侧栏
        rule.onAllNodesWithTag("one-handed-side-rail").assertCountEquals(0)

        // 随后系统窗口完成真实测量（411x290dp），立刻对齐并显示单手侧栏
        hostWidth = 411
        hostHeight = 290
        rule.waitForIdle()
        rule.onNodeWithTag("one-handed-switch-side").assertExists()

        // 悬浮与固定在 0 尺寸及正常尺寸间反复切换均不崩溃
        floating = true
        hostWidth = 0
        hostHeight = 0
        rule.waitForIdle()
        floating = false
        rule.waitForIdle()
        hostWidth = 411
        hostHeight = 290
        rule.waitForIdle()
        rule.onNodeWithTag("fixed-keyboard-card").assertExists()
    }

    /**
     * 发版前 P0 门禁（1.16.10 首帧宽 0 闪退）：宿主宽高走一遍 0、0.5、1、411、960、2048 dp，
     * 固定/悬浮都试，每次改尺寸后只推进 16 ms，让动画停在中间帧，再推进到结束。任何一帧抛异常测试就失败。
     */
    @Test fun everyHostSizeAndAnimationFrameRendersWithoutCrash() {
        val palette = resolveKeyboardPalette("pure_black", true)
        val sizes = listOf(0f, 0.5f, 1f, 411f, 960f, 2048f)
        var hostWidth by androidx.compose.runtime.mutableFloatStateOf(0f)
        var hostHeight by androidx.compose.runtime.mutableFloatStateOf(0f)
        var floating by androidx.compose.runtime.mutableStateOf(false)
        var cardWidth by mutableIntStateOf(335)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    Box(
                        modifier = Modifier.width(hostWidth.dp).height(hostHeight.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        FloatingKeyboardContainer(
                            isFloatingMode = floating,
                            scaleFactor = 1f,
                            offsetX = 0,
                            offsetY = 0,
                            contentHeightDp = 290,
                            backgroundColor = palette.background,
                            onDrag = { _, _ -> },
                            onDragEnd = {},
                            fixedWidthDp = cardWidth,
                            fixedOffsetX = 38,
                            resolvedWidthDp = cardWidth,
                            sidesFilled = false,
                            onOneHandedSwitchSide = {},
                            onOneHandedExpand = {},
                            onOneHandedResize = {},
                        ) {
                            Box(Modifier.fillMaxSize()) { Text("CyIME") }
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        for (mode in listOf(false, true)) for (card in listOf(335, 411, 2048)) for (w in sizes) for (h in listOf(0f, 1f, 290f)) {
            floating = mode
            cardWidth = card
            hostWidth = w
            hostHeight = h
            rule.mainClock.advanceTimeBy(16)  // 动画中间帧
            rule.mainClock.advanceTimeBy(1000)
        }
        rule.mainClock.autoAdvance = true
        hostWidth = 411f
        hostHeight = 290f
        floating = false
        cardWidth = 335
        rule.waitForIdle()
        rule.onNodeWithTag("fixed-keyboard-card").assertExists()
    }
}
