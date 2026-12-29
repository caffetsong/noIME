package com.kingzcheung.xime.ui.render

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.keyboard.ToolbarAction
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem
import com.kingzcheung.xime.ui.keyboard.*
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import com.kingzcheung.xime.ui.theme.resolveKeyboardPalette
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h640dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SplitJoinRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val bounds = ResizeRect(0f, 0f, 960f, 460f)
    private val full = bounds.copy(top = 120f)
    private val rect = mutableStateOf(full)
    private val split = mutableStateOf(true)
    private val gap = mutableStateOf<Float?>(0.25f)
    private val measured = SplitKeyboardGap()
    private val motion = SplitJoinMotion()
    private val changes = mutableListOf<Boolean>()
    private var commits = 0
    private var confirmed = false
    private val editing = mutableStateOf(true)
    private val frame get() = rule.onNodeWithTag("keyboard-resize-frame", true)

    private fun show(floating: Boolean = false, target: ResizeRect = full) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        val vm = KeyboardViewModel(app)
        val schema = "double_pinyin_flypy"
        KeysConfigHelper.setActiveKeyboardSchema(schema)
        vm.resetKeyboard(false, schema)
        rule.setContent {
            if (!editing.value) return@setContent
            val palette = resolveKeyboardPalette("soft_blue", false)
            val preview = KeyboardResizePreviewState(rect = rect.value, initialRect = full, bounds = bounds,
                nonSplitRect = target, onRectChange = { rect.value = it }, splitGapFraction = gap.value,
                onSplitGapChange = { gap.value = it }, onSplitGapCommit = { commits++ })
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalKeyboardPalette provides palette,
                LocalKeyboardResizePreviewState provides preview, LocalSplitJoinMotion provides motion,
                LocalSplitKeyboardGap provides measured, LocalSplitGapPreview provides gap,
                LocalKeyboardExplicitWidth provides true, LocalKeyboardInputPreferences provides
                    KeyboardInputPreferences(splitKeyboardEnabled = split.value)) {
                MaterialTheme {
                    Box(Modifier.size(960.dp, 460.dp).background(Color.DarkGray).testTag("board")) {
                        FloatingKeyboardContainer(floating, 1f, offsetX = 0, offsetY = 0, contentHeightDp = 340,
                            onDrag = { _, _ -> }, onDragEnd = {}, previewRectState = rect) {
                            Column(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .background(palette.background).splitGapCutout(measured)) {
                                CandidateBar(CandidateBarState.Idle,
                                    toolbarActions = listOf(ToolbarButton.EMOJI, ToolbarButton.EDIT, ToolbarButton.CLIPBOARD,
                                        ToolbarButton.VOICE).map { ToolbarAction(ToolbarButtonItem.Builtin(it)) {} },
                                    visuals = CandidateBarVisuals(palette.background, palette.text, palette.function,
                                        palette.accent, isDarkTheme = false), callbacks = CandidateBarCallbacks({}))
                                KeyboardLayout({}, vm, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                                    KeyboardUiState(currentSchemaId = schema, themeId = "soft_blue", isFloatingMode = floating),
                                    false, Modifier.fillMaxSize())
                            }
                        }
                        KeyboardResizeOverlay(340, 340, 0, floating, onHeightChange = {}, onBottomPaddingChange = {},
                            onOpacityChange = {}, onReset = {}, onConfirm = { _, _, _, _ -> confirmed = true },
                            onCancel = {}, isSplitKeyboard = split.value,
                            onSplitKeyboardChange = { changes += it; split.value = it })
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun start(left: Boolean) {
        val hole = rule.runOnIdle { requireNotNull(measured.hole(460f)) }
        frame.performTouchInput { down(Offset(if (left) hole.left else hole.right, full.top + 12f)) }
    }

    private fun shot(label: String) {
        val dir = System.getenv("CYIME_RENDER_OUT") ?: return
        val board = rule.onNodeWithTag("board").fetchSemanticsNode().boundsInRoot
        val image = Bitmap.createBitmap(960, 460, Bitmap.Config.ARGB_8888)
        rule.runOnIdle {
            rule.activity.window.decorView.draw(Canvas(image).apply { translate(-board.left, -board.top) })
        }
        File(dir, "join-$label.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // BoxWithConstraints 在布局阶段子组合。每帧让 Android 完成布局，再读取这一帧的动画值。
    private fun advanceUntil(done: () -> Boolean) {
        repeat(32) {
            rule.mainClock.advanceTimeByFrame()
            if (rule.runOnIdle(done)) return
        }
        fail("join=${motion.active?.travel}, switched=$changes, gap=${gap.value}")
    }

    @Test fun leftEdgeSpringsShutBeforeUpAndDoesNotReopenUnderTheSameFinger() {
        show()
        shot("0")
        start(left = true)
        frame.performTouchInput { moveBy(Offset(72f, 0f)) }
        rule.runOnIdle {
            assertTrue(split.value)
            assertTrue(gap.value!! < 0.25f)
            assertNull(motion.active)
            assertTrue(ImeHighRefresh.active)
        }
        shot("1")
        rule.mainClock.autoAdvance = false
        frame.performTouchInput { repeat(16) { moveBy(Offset(2f, 0f)) } }
        advanceUntil { (motion.active?.travel ?: 0f) > 0.15f }
        val running = rule.runOnIdle { requireNotNull(motion.active) }
        assertTrue("progress = ${running.travel}", running.travel > 0f && running.travel < 1f)
        shot("2")
        rule.mainClock.advanceTimeBy(48)
        shot("3")
        advanceUntil { running.joined }
        rule.mainClock.advanceTimeBy(48)
        rule.runOnIdle {
            assertTrue(running.joined)
            assertTrue(running.width < full.width)
            assertTrue(ImeHighRefresh.active)
        }
        shot("4")
        rule.mainClock.advanceTimeBy(600)
        rule.runOnIdle {
            assertNull(motion.active)
            assertEquals(listOf(false), changes)
            assertEquals(full, rect.value)
            assertFalse(ImeHighRefresh.active)
        }
        shot("5")
        rule.mainClock.autoAdvance = true
        frame.performTouchInput { moveBy(Offset(-170f, 0f)); up() }
        rule.onNodeWithTag("keyboard-resize-split-button", true).performClick()
        rule.runOnIdle { assertEquals(listOf(false, true), changes); assertEquals(0.25f, gap.value!!, 0f) }
    }

    @Test fun fastRightEdgeRestoresOffsetFloatingCardAndKeepsHeight() {
        val narrow = full.copy(left = 185f, right = 845f)
        show(floating = true, target = narrow.copy(top = 0f))
        start(left = false)
        rule.mainClock.autoAdvance = false
        frame.performTouchInput { moveBy(Offset(-150f, 0f)); up() }
        advanceUntil { (motion.active?.travel ?: 0f) > 0.4f }
        rule.runOnIdle { assertTrue(motion.active!!.width in 661f..959f) }
        shot("float-moving")
        rule.mainClock.autoAdvance = true
        rule.runOnIdle { assertEquals(narrow, rect.value); assertEquals(listOf(false), changes) }
        shot("float-end")
    }

    @Test fun reverseBeforeThresholdRemainsSplitAndCommitsAdjustedGap() {
        show()
        start(left = false)
        frame.performTouchInput { moveBy(Offset(-64f, 0f)); moveBy(Offset(28f, 0f)); up() }
        rule.onNodeWithContentDescription("确认").performClick()
        rule.runOnIdle {
            assertTrue(confirmed)
            assertEquals(1, commits)
            assertTrue(gap.value!! in 0.09f..0.24f)
            assertTrue(changes.isEmpty())
        }
    }

    @Test fun confirmDuringSnapClosesOnlyOnceAndNeverPersistsTheClosingGap() {
        val narrow = full.copy(left = 80f, right = 800f)
        show(target = narrow)
        start(left = true)
        rule.mainClock.autoAdvance = false
        frame.performTouchInput { moveBy(Offset(140f, 0f)); up() }
        advanceUntil { (motion.active?.travel ?: 0f) > 0.05f }
        rule.runOnIdle { assertTrue(changes.isEmpty()) }
        rule.onNodeWithContentDescription("确认").performClick()
        rule.mainClock.autoAdvance = true
        rule.runOnIdle {
            assertTrue(confirmed)
            assertEquals(listOf(false), changes)
            assertEquals(narrow, rect.value)
            assertEquals(0, commits)
            assertFalse(ImeHighRefresh.active)
        }
    }

    @Test fun oldNarrowSettingNeverClosesWhenPulledOutward() {
        gap.value = 0.06f
        show()
        start(left = true)
        frame.performTouchInput { moveBy(Offset(-48f, 0f)); up() }
        rule.runOnIdle {
            assertTrue(changes.isEmpty())
            assertTrue(gap.value!! > 0.08f)
            assertFalse(ImeHighRefresh.active)
        }
    }

    @Test fun leavingResizeBeforeContactCancelsPendingSwitchAndRefreshRequest() {
        show()
        start(left = true)
        rule.mainClock.autoAdvance = false
        frame.performTouchInput { moveBy(Offset(140f, 0f)); up() }
        advanceUntil { (motion.active?.travel ?: 0f) > 0.05f }
        rule.runOnIdle {
            assertTrue(ImeHighRefresh.active)
            editing.value = false
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(650)
        rule.mainClock.autoAdvance = true
        rule.runOnIdle {
            assertTrue(changes.isEmpty())
            assertEquals(0, commits)
            assertFalse(ImeHighRefresh.active)
        }
    }

    @Test fun continuousDragAndReboundWithRealStaggeredRows() {
        show()
        start(left = true)
        rule.mainClock.autoAdvance = false
        var running: SplitJoin? = null
        var narrowed = false
        var previous = Float.MAX_VALUE
        repeat(52) { tick ->
            if (tick in 1..20) frame.performTouchInput { moveBy(Offset(5f, 0f)) }
            rule.mainClock.advanceTimeByFrame()
            rule.runOnIdle {
                val join = motion.active ?: return@runOnIdle
                running = join
                if (join.joined) return@runOnIdle
                val seam = (join.visibleRight - join.visibleLeft).coerceAtLeast(0f)
                assertTrue("seam grew at $tick", seam <= previous + 0.1f)
                previous = seam
                if (join.overlap > 0f) narrowed = true
            }
            shot("motion-${tick.toString().padStart(2, '0')}")
        }
        frame.performTouchInput { up() }
        rule.mainClock.autoAdvance = true
        rule.runOnIdle {
            assertTrue("row clipping: ${running?.rows}, ${running?.leftCut}..${running?.rightCut}", narrowed)
            assertTrue(running?.joined == true)
            assertEquals(listOf(false), changes)
            assertFalse(ImeHighRefresh.active)
        }
    }

    @Test fun narrowGapSlightInwardAdjustmentDoesNotJumpToMiddleOrTriggerMerge() {
        // 窄缝（如 12% 自动最小缝）长按内侧边向内微调 24dp（过触摸阈值且 < SPLIT_JOIN_MIN_DRAG_DP，即使缝宽已压到 <= 0.08）
        // 应平滑缩窄中缝，不能一碰就跳到中间触发吸合合并。
        gap.value = 0.12f
        val narrow = full.copy(left = 220f, right = 740f)
        show(target = narrow)
        start(left = true)
        frame.performTouchInput { moveBy(Offset(18f, 0f)); moveBy(Offset(24f, 0f)); up() }
        rule.runOnIdle {
            assertNull("微调窄缝不应触发吸合合并", motion.active)
            assertTrue("分体状态必须保留", split.value)
            assertTrue("不应回调关闭分体", changes.isEmpty())
            assertEquals("不应跳到中间窄键盘", full, rect.value)
            assertTrue("缝宽应正常缩窄: ${gap.value}", gap.value!! in SplitKeyboardGeometry.MIN_GAP_FRACTION..0.11f)
        }
    }

    @Test fun tabletPortraitWithSplitPreferenceOnShowsNormalResizeWithoutSplitBoundaries() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        KeyboardThemes.initFromConfig(app)
        AppFonts.initialize(app)
        com.kingzcheung.xime.settings.SettingsPreferences.setSplitKeyboardEnabled(app, true)
        KeyboardFoldState.fold = null
        val vm = KeyboardViewModel(app)
        val portraitRect = mutableStateOf(ResizeRect(0f, 120f, 800f, 460f))
        val portraitBounds = ResizeRect(0f, 0f, 800f, 460f)
        rule.setContent {
            val portraitConfig = android.content.res.Configuration(androidx.compose.ui.platform.LocalConfiguration.current).apply {
                screenWidthDp = 800
                screenHeightDp = 1280
                smallestScreenWidthDp = 800
                orientation = android.content.res.Configuration.ORIENTATION_PORTRAIT
            }
            val palette = resolveKeyboardPalette("soft_blue", false)
            val splitSupported = SplitKeyboardGeometry.fitsScreen(portraitConfig, null)
            val splitShown = com.kingzcheung.xime.settings.SettingsPreferences.isSplitKeyboardShown(app, 800, 1280, 800)
            val preview = KeyboardResizePreviewState(
                rect = portraitRect.value,
                initialRect = ResizeRect(0f, 120f, 800f, 460f),
                bounds = portraitBounds,
                onRectChange = { portraitRect.value = it },
            )
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalConfiguration provides portraitConfig,
                LocalDensity provides Density(1f),
                LocalKeyboardPalette provides palette,
                LocalKeyboardResizePreviewState provides preview,
                LocalSplitJoinMotion provides motion,
                LocalSplitKeyboardGap provides measured,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(splitKeyboardEnabled = splitShown),
            ) {
                MaterialTheme {
                    Box(Modifier.size(800.dp, 460.dp).background(Color.DarkGray).testTag("portrait-board")) {
                        FloatingKeyboardContainer(false, 1f, offsetX = 0, offsetY = 0, contentHeightDp = 340,
                            onDrag = { _, _ -> }, onDragEnd = {}, previewRectState = portraitRect) {
                            Column(Modifier.fillMaxSize().background(palette.background)) {
                                CandidateBar(CandidateBarState.Idle,
                                    toolbarActions = listOf(ToolbarButton.EMOJI, ToolbarButton.EDIT, ToolbarButton.CLIPBOARD,
                                        ToolbarButton.VOICE).map { ToolbarAction(ToolbarButtonItem.Builtin(it)) {} },
                                    visuals = CandidateBarVisuals(palette.background, palette.text, palette.function,
                                        palette.accent, isDarkTheme = false), callbacks = CandidateBarCallbacks({}))
                                KeyboardLayout({}, vm, KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}),
                                    KeyboardUiState(currentSchemaId = "double_pinyin_flypy", themeId = "soft_blue"),
                                    false, Modifier.fillMaxSize())
                            }
                        }
                        KeyboardResizeOverlay(340, 340, 0, false, onHeightChange = {}, onBottomPaddingChange = {},
                            onOpacityChange = {}, onReset = {}, onConfirm = { _, _, _, _ -> },
                            onCancel = {}, isSplitKeyboard = splitShown, splitKeyboardSupported = splitSupported,
                            onSplitKeyboardChange = { changes += it })
                    }
                }
            }
        }
        rule.waitForIdle()
        System.getenv("CYIME_RENDER_OUT")?.let { dir ->
            File(dir).mkdirs()
            val board = rule.onNodeWithTag("portrait-board").fetchSemanticsNode().boundsInRoot
            val image = Bitmap.createBitmap(800, 460, Bitmap.Config.ARGB_8888)
            rule.runOnIdle {
                rule.activity.window.decorView.draw(Canvas(image).apply { translate(-board.left, -board.top) })
            }
            File(dir, "tablet-portrait-no-split-resize.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // 平板竖屏不得出现分体中缝与分体边界调整提示，应显示常规固定键盘调节框，拖左边只是缩窄左边界（不触发分体合并）。
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("split-keyboard-gap"), true).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("keyboard-resize-split-hint"), true).fetchSemanticsNodes().size)
        assertEquals(1, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("keyboard-resize-fixed-move-bar"), true).fetchSemanticsNodes().size)
        frame.performTouchInput {
            down(Offset(4f, 260f))
            moveBy(Offset(140f, 0f))
            up()
        }
        rule.runOnIdle {
            assertNull(motion.active)
            assertTrue(changes.isEmpty())
            assertTrue("左边界应向内收窄供单手停靠，右边界保持贴右", portraitRect.value.left > 100f && portraitRect.value.right == 800f)
            assertTrue("存着的横屏分体开关保持不变", com.kingzcheung.xime.settings.SettingsPreferences.isSplitKeyboardEnabled(app))
        }
        com.kingzcheung.xime.settings.SettingsPreferences.setSplitKeyboardEnabled(app, false)
    }
}
