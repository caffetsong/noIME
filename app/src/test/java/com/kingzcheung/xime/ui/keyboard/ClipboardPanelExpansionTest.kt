package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.BroadcastFrameClock
import com.kingzcheung.xime.keyboard.KeyboardPage
import com.kingzcheung.xime.keyboard.MainType
import com.kingzcheung.xime.keyboard.OverlayRoute
import com.kingzcheung.xime.keyboard.PanelType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardPanelExpansionTest {
    private val main = KeyboardPage.Main(MainType.FULL)
    private fun overlay(route: OverlayRoute) = KeyboardPage.Overlay(route, emptyList(), main)

    @Test fun clipboardTabsSplitWordsAndArrangeAcceptExpansion() {
        val routes = (0..2).map { OverlayRoute.Clipboard(it) } +
            listOf(OverlayRoute.SplitWords("文字"), OverlayRoute.ClipboardTranslate("文字"), OverlayRoute.ToolbarCustomize)
        for (route in routes) {
            val page = overlay(route)
            assertTrue(clipboardPanelCanExpand(page, false, false))
            assertFalse(clipboardPanelCanExpand(page, true, false))
            assertFalse(clipboardPanelCanExpand(page, false, true))
        }
        for (page in listOf(main, KeyboardPage.Main(MainType.HANDWRITING),
            KeyboardPage.Panel(PanelType.NUMBER, MainType.FULL), overlay(OverlayRoute.Menu),
            overlay(OverlayRoute.Emoji), overlay(OverlayRoute.Edit))) {
            assertFalse("$page", clipboardPanelCanExpand(page, false, false))
        }
    }

    @Test fun heightReservesBarsPaddingAndFloatingOffset() {
        assertEquals(ClipboardPanelBounds(280, 640), clipboardPanelBounds(280, 800, 0))
        assertEquals(ClipboardPanelBounds(280, 640), clipboardPanelBounds(280, 800, 80))
        assertEquals(ClipboardPanelBounds(280, 500), clipboardPanelBounds(280, 800, 300))
        assertEquals(ClipboardPanelBounds(270, 270), clipboardPanelBounds(280, 300, 30))
        for (screen in listOf(240, 360, 800, 1280)) for (normal in listOf(180, 280, 500)) {
            for (reserved in listOf(0, 24, 80, 160)) {
                val bounds = clipboardPanelBounds(normal, screen, reserved)
                assertTrue(bounds.collapsed in 1..bounds.expanded)
                assertTrue(bounds.expanded + reserved <= screen)
            }
        }
    }

    @Test fun tinyAndInvalidAvailableSpaceNeverCreatesReversedBounds() {
        assertEquals(ClipboardPanelBounds(1, 1), clipboardPanelBounds(0, 0, 10))
        assertEquals(ClipboardPanelBounds(100, 240), clipboardPanelBounds(100, 300, -20))
        assertFalse(ClipboardPanelBounds(270, 270).shouldExpand(270f))
    }

    @Test fun dragTracksDistanceBothWaysAndHasNoCoordinateFeedback() {
        val drag = ClipboardPanelDrag(ClipboardPanelBounds(200, 500), 200f, 700f)
        assertEquals(245f, drag.heightAt(655f), 0f)
        assertEquals(310f, drag.heightAt(590f), 0f)
        // Toolbar moving to a different local origin must not add another 110 dp.
        assertEquals(310f, drag.heightAt(590f), 0f)
        assertEquals(260f, drag.heightAt(640f), 0f)
        assertEquals(200f, drag.heightAt(700f), 0f)
    }

    @Test fun dragClampsWithoutLosingOriginAfterOverscroll() {
        val drag = ClipboardPanelDrag(ClipboardPanelBounds(200, 500), 350f, 700f)
        assertEquals(500f, drag.heightAt(0f), 0f)
        assertEquals(400f, drag.heightAt(650f), 0f)
        assertEquals(200f, drag.heightAt(1000f), 0f)
        assertEquals(300f, drag.heightAt(750f), 0f)
    }

    @Test fun shortSlowDragReturnsAndLongerDragExpands() = runTest {
        val changes = mutableListOf<Boolean>()
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), backgroundScope, changes::add)
        panel.beginDrag(700f)
        panel.dragTo(650f)
        assertEquals(250f, panel.height, 0f) // No early jump to expanded.
        panel.finishDrag()
        panel.beginDrag(700f)
        panel.dragTo(500f)
        panel.finishDrag()
        assertEquals(listOf(false, true), changes)
        panel.dispose()
    }

    @Test fun twentyPercentMovementSettlesBothWaysButSmallerSlowMovesReturn() {
        val bounds = ClipboardPanelBounds(200, 500)
        assertFalse(bounds.shouldExpand(259f, 200f, false))
        assertTrue(bounds.shouldExpand(260f, 200f, false))
        assertTrue(bounds.shouldExpand(441f, 500f, true))
        assertFalse(bounds.shouldExpand(440f, 500f, true))
        assertFalse(bounds.shouldExpand(210f, 200f, false, velocityY = -20f))
        assertTrue(bounds.shouldExpand(490f, 500f, true, velocityY = 20f))
    }

    @Test fun quickShortFlicksUseVelocityAndBacktrackingUsesTheFinalDirection() {
        val bounds = ClipboardPanelBounds(200, 500)
        assertTrue(bounds.shouldExpand(215f, 200f, false, velocityY = -600f))
        assertFalse(bounds.shouldExpand(485f, 500f, true, velocityY = 600f))
        assertFalse(bounds.shouldExpand(275f, 200f, false, velocityY = 600f))
        assertTrue(bounds.shouldExpand(425f, 500f, true, velocityY = -600f))
        assertFalse(bounds.shouldExpand(205f, 200f, false, velocityY = Float.NaN))
    }

    // 他 12-13「剪贴板自定义大小 无效」：松手停在哪就是哪，下次展开回到这个高度。
    @Test fun slowReleaseRestsWhereTheFingerLeftIt() {
        val bounds = ClipboardPanelBounds(200, 500)
        assertEquals(350f, bounds.settle(350f, 200f, false)!!, 0f)
        assertEquals(300f, bounds.settle(300f, 500f, true)!!, 0f)
        assertEquals(330f, bounds.settle(330f, 350f, true, velocityY = 100f)!!, 0f)
        assertNull("small slow pulls still return", bounds.settle(259f, 200f, false))
        assertEquals("near the top goes to the top", 500f, bounds.settle(480f, 200f, false)!!, 0f)
        assertNull("near the bottom returns", bounds.settle(220f, 350f, true))
        assertEquals("quick upward flick goes to the top", 500f, bounds.settle(230f, 200f, false, velocityY = -600f)!!, 0f)
        assertNull("quick downward flick returns", bounds.settle(430f, 500f, true, velocityY = 600f))
        assertNull(ClipboardPanelBounds(270, 270).settle(270f))
    }

    @Test fun pulledHeightIsAShareOfTheRange() {
        val bounds = ClipboardPanelBounds(200, 500)
        assertEquals(350, bounds.pulled(.5f))
        assertEquals(500, bounds.pulled(1f))
        assertEquals(500, bounds.pulled(Float.NaN))
        assertEquals(200, bounds.pulled(-1f))
        assertEquals(.5f, bounds.shareOf(350f), .0001f)
        assertEquals(270, ClipboardPanelBounds(270, 270).pulled(.5f))
        // Rotation or another keyboard height keeps the same share.
        assertEquals(300, ClipboardPanelBounds(100, 500).pulled(bounds.shareOf(350f)))
    }

    @Test fun releasedHeightIsRememberedAndReusedWhenExpandingAgain() = runTest {
        val changes = mutableListOf<Boolean>()
        val pulls = mutableListOf<Float>()
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), backgroundScope, changes::add)
        panel.onPullChange = pulls::add
        assertEquals(1f, panel.pull, 0f)
        panel.beginDrag(700f)
        panel.dragTo(550f)
        panel.finishDrag()
        assertEquals(listOf(true), changes)
        assertEquals(listOf(.5f), pulls)
        assertEquals(350, panel.contentHeight)
        panel.animateTo(false)
        assertEquals(200, panel.contentHeight)
        panel.animateTo(true)
        assertEquals(350, panel.contentHeight)
        panel.dispose()

        val restored = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), backgroundScope) {}
        restored.pull = .5f
        restored.animateTo(true)
        assertEquals(350, restored.contentHeight)
        restored.dispose()
    }

    @Test fun cancelledQuickFlickDoesNotApplyItsVelocity() = runTest {
        val changes = mutableListOf<Boolean>()
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), backgroundScope, changes::add)
        panel.beginDrag(700f)
        panel.dragTo(680f)
        panel.finishDrag(cancelled = true, velocityY = -2000f)
        assertEquals(listOf(false), changes)
        panel.dispose()
    }

    @Test fun cancelRestoresThePreviousTargetInsteadOfCommittingADrag() = runTest {
        val changes = mutableListOf<Boolean>()
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), backgroundScope, changes::add)
        panel.beginDrag(700f)
        panel.dragTo(400f)
        panel.finishDrag(cancelled = true)
        assertEquals(listOf(false), changes)
        panel.animateTo(true)
        panel.beginDrag(700f)
        panel.dragTo(900f)
        panel.finishDrag(cancelled = true)
        assertEquals(listOf(false, true), changes)
        panel.dispose()
    }

    @Test fun expansionAnimationInterpolatesAndCanBeInterruptedByTheFinger() = runTest {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(backgroundScope.coroutineContext + clock)
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), scope) {}
        panel.animateTo(true)
        runCurrent()
        clock.sendFrame(0L)
        runCurrent()
        clock.sendFrame(100_000_000L)
        runCurrent()
        val middle = panel.height
        assertTrue("Animation must pass through intermediate heights: $middle", middle > 200f && middle < 500f)
        panel.beginDrag(700f)
        panel.dragTo(720f)
        assertEquals(middle - 20f, panel.height, .001f)
        clock.sendFrame(300_000_000L)
        runCurrent()
        assertEquals(middle - 20f, panel.height, .001f)
        panel.dispose()
    }

    @Test fun completedAnimationAndDisposalLeaveNoFurtherDragCallbacks() = runTest {
        val clock = BroadcastFrameClock()
        var changes = 0
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500),
            CoroutineScope(backgroundScope.coroutineContext + clock)) { changes++ }
        panel.animateTo(true)
        runCurrent(); clock.sendFrame(0L); runCurrent()
        clock.sendFrame(300_000_000L); runCurrent()
        assertEquals(500f, panel.height, .001f)
        panel.beginDrag(600f)
        panel.dispose()
        panel.finishDrag()
        assertEquals(0, changes)
    }
    @Test fun motionCoversDragAndSnapAndOldCancellationCannotUnfreezeANewGesture() = runTest {
        val clock = BroadcastFrameClock()
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500),
            CoroutineScope(backgroundScope.coroutineContext + clock)) {}
        assertFalse(panel.isInMotion)
        panel.beginDrag(700f)
        panel.dragTo(450f) // 停在中途（拉满 500 就没有吸附动画可查）
        assertTrue(panel.isInMotion)
        assertEquals("fixed-card sizes stay at the old endpoint while dragging", 200, panel.contentHeight)
        // 停在松手处（12-13）时没有收拢动画；这里查的是「收拢途中不解冻」，走吸附那条路。
        panel.finishDrag(free = false)
        assertTrue("release must not unfreeze the texture before settling", panel.isInMotion)
        assertEquals(500, panel.contentHeight)
        runCurrent(); clock.sendFrame(0L); runCurrent()
        clock.sendFrame(100_000_000L); runCurrent()
        panel.beginDrag(700f)
        panel.dragTo(720f)
        runCurrent() // let the cancelled old animation execute its finally block
        assertTrue(panel.isInMotion)
        panel.finishDrag(cancelled = true)
        assertEquals(500, panel.contentHeight)
        runCurrent(); clock.sendFrame(400_000_000L); runCurrent()
        clock.sendFrame(700_000_000L); runCurrent()
        assertFalse(panel.isInMotion)
        assertEquals(500f, panel.height, .001f)
        panel.beginDrag(700f)
        panel.dispose()
        runCurrent()
        assertFalse("closing/changing page cannot leave a frozen backdrop", panel.isInMotion)
    }

}
