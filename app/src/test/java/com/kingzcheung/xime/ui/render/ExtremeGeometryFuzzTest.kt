package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.ui.keyboard.FloatingKeyboardContainer
import com.kingzcheung.xime.ui.keyboard.KeyboardFold
import com.kingzcheung.xime.ui.keyboard.OneHandedSide
import com.kingzcheung.xime.ui.keyboard.SplitPlacement
import com.kingzcheung.xime.ui.keyboard.T9SplitPlacement
import com.kingzcheung.xime.ui.keyboard.computeOneHandedTarget
import com.kingzcheung.xime.ui.keyboard.hardwareGrowOnlyWidth
import com.kingzcheung.xime.ui.keyboard.railScrollIndicator
import com.kingzcheung.xime.ui.keyboard.resolveOneHandedSideState
import com.kingzcheung.xime.ui.keyboard.resolvedFixedKeyboardWidth
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * 全键盘布局与容器极端几何边界属性测试（事前拦截 0×0 / 0.5dp / 极窄小窗 / NaN / 切换帧崩溃）：
 * - 验证所有纯几何函数在负数、0、亚像素、常规及超大屏输入下恒满足非负区间与不越界数学不变量；
 * - 验证 Compose 键盘宿主与侧栏滚动条在 0×0 → 2×2 → 6×6 → 120×60 → 411×290 → 960×400 连续突变与固定/悬浮切换时不抛任何异常。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h852dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExtremeGeometryFuzzTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `layout math invariants hold across zero subpixel negative and extreme widths`() {
        val widths = listOf(-50f, 0f, 0.1f, 0.5f, 1f, 2f, 36f, 100f, 240f, 320f, 393f, 411f, 600f, 960f, 2048f, Float.NaN)
        val gaps = listOf(0f, 0.08f, 0.25f, 0.5f)
        val gutters = listOf(0f, 4f, 16f)
        val outers = listOf(null, -10f, 0f, 24f, 200f, 1000f, Float.NaN)

        for (w in widths) {
            if (w.isFinite()) {
                val hostInt = w.roundToInt()
                for (savedW in listOf(-1, 0, 180, 335, 500, 1200)) {
                    val rw = resolvedFixedKeyboardWidth(hostInt.coerceAtLeast(1), savedW)
                    assertTrue("resolvedFixedKeyboardWidth($hostInt, $savedW)=$rw <= 0", rw > 0)
                }
                for (side in OneHandedSide.entries) {
                    val target = computeOneHandedTarget(
                        availableWidthDp = hostInt,
                        preferredSide = side,
                        leftCutoutDp = 12f,
                        rightCutoutDp = 8f,
                        fold = KeyboardFold(
                            left = 320f,
                            top = 0f,
                            right = 340f,
                            bottom = 500f,
                            windowWidth = 660f,
                            windowHeight = 500f,
                            vertical = true,
                            halfOpened = false,
                        ),
                    )
                    if (target != null) {
                        assertTrue(target.widthDp in 1..hostInt.coerceAtLeast(1))
                        val travel = (hostInt - target.widthDp) / 2f
                        assertTrue(travel >= -0.5f)
                    }
                }
            }

            for (cardLeft in listOf(-20f, 0f, 40f, 300f)) {
                for (cardRight in listOf(0f, 1f, 335f, 500f)) {
                    val sideState = resolveOneHandedSideState(
                        hostWidthDp = w,
                        cardLeftDp = cardLeft,
                        cardRightDp = cardRight,
                        leftCutoutDp = 10f,
                        rightCutoutDp = 10f,
                    )
                    assertTrue(sideState.railWidthDp >= 0f)
                }
            }

            if (w.isFinite() && w >= 0f) {
                for (gap in gaps) {
                    for (gutter in gutters) {
                        for (outer in outers) {
                            val sp = SplitPlacement.resolve(w, gap, gutter, panels = null, outerDp = outer)
                            assertTrue(sp.sides.first >= 0f && sp.sides.second >= 0f)
                            assertTrue(sp.gapFraction in 0f..1f)
                            val t9 = T9SplitPlacement.edges(w, gutter, gap, outer ?: 0f)
                            assertTrue(t9.half >= 0f)
                        }
                    }
                }
            }
        }

        for (maxPx in listOf(-10, 0, 1, 20, 400)) {
            for (stepPx in listOf(-5, 0, 1, 32)) {
                val res = hardwareGrowOnlyWidth(current = 50, natural = 120, stepPx = stepPx, maxPx = maxPx)
                if (maxPx <= 0) assertTrue(res == 0) else assertTrue(res in 0..maxPx)
            }
        }
    }

    @Test
    fun `compose keyboard container and sideRailScrollbar survive zero tiny and rapid size transitions`() {
        val palette = resolveKeyboardPalette("pure_black", true)
        var hostW by mutableIntStateOf(0)
        var hostH by mutableIntStateOf(0)
        var floating by mutableStateOf(false)
        var offsetX by mutableIntStateOf(38)
        var cardW by mutableIntStateOf(335)

        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalKeyboardPalette provides palette) {
                    val listState = rememberLazyListState()
                    LaunchedEffect(hostW, hostH) {
                        runCatching { listState.scrollBy(6f) }
                    }
                    Box(
                        modifier = Modifier
                            .width(hostW.dp)
                            .height(hostH.dp)
                            .background(Color.Black),
                    ) {
                        FloatingKeyboardContainer(
                            isFloatingMode = floating,
                            scaleFactor = 1f,
                            offsetX = offsetX,
                            offsetY = 12,
                            contentHeightDp = 290,
                            backgroundColor = palette.background,
                            onDrag = { _, _ -> },
                            onDragEnd = {},
                            fixedWidthDp = cardW,
                            fixedOffsetX = offsetX,
                            resolvedWidthDp = cardW,
                            sidesFilled = true,
                            symmetricSides = true,
                            onOneHandedSwitchSide = { offsetX = -offsetX },
                            onOneHandedExpand = { cardW = 411; offsetX = 0 },
                            onOneHandedResize = {},
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .railScrollIndicator(listState, palette.text),
                            ) {
                                items(24) { idx ->
                                    Text("符号$idx", modifier = Modifier.height(36.dp), color = palette.text)
                                }
                            }
                        }
                    }
                }
            }
        }

        val viewportSweep = listOf(
            0 to 0,
            1 to 1,
            2 to 4,
            6 to 6,      // < 8dp: triggers SideRail negative track boundary if unguarded
            411 to 0,
            0 to 290,
            120 to 60,   // ultra-narrow split/freeform window
            320 to 220,
            411 to 290,
            960 to 400,
            0 to 0,
            411 to 290,
        )
        for ((w, h) in viewportSweep) {
            hostW = w
            hostH = h
            rule.waitForIdle()
            floating = !floating
            rule.waitForIdle()
        }
    }
}
