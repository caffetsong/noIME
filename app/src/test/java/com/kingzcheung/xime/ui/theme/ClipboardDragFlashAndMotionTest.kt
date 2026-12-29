package com.kingzcheung.xime.ui.theme

import android.graphics.Rect
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import com.kingzcheung.xime.service.clipboardPreExpandedTopPx
import com.kingzcheung.xime.ui.keyboard.ClipboardPanelBounds
import com.kingzcheung.xime.ui.keyboard.ClipboardPanelExpansion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClipboardDragFlashAndMotionTest {

    @Test fun sameLogicalImageSourceNeverTriggersFadeResetOrBlankFrame() {
        val slot = BackgroundImageSlot()
        val sourceA = "themes/custom-keyboard-bg-1797000000000.jpg"
        val sourceB = "themes/custom-keyboard-bg-slide-1797000000001.jpg"
        slot.update(sourceA, { null }, {})
        assertEquals(1f, slot.fade.floatValue, 0f)
        assertEquals(0, slot.fadeToken)
        assertNull(slot.previousDraw)

        // 模拟剪贴板拖动与松手时同一张自定义图片换新闭包/新布局框：不得重置 fade 为 0 或触发 800ms 淡入。
        slot.update(String(sourceA.toCharArray()), { null }, {})
        assertEquals(1f, slot.fade.floatValue, 0f)
        assertEquals(0, slot.fadeToken)
        assertNull(slot.previousDraw)

        // 真正轮播换到另一张图时才淡入淡出，且保留 previousDraw。
        slot.update(sourceB, { null }, {})
        assertEquals(0f, slot.fade.floatValue, 0f)
        assertEquals(1, slot.fadeToken)
        assertNotNull(slot.previousDraw)
    }

    private class StubImageBitmap(
        override val width: Int = 100,
        override val height: Int = 100,
    ) : ImageBitmap {
        override val config = androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
        override val colorSpace = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    @Test fun persistentUnblurredPictureReusesSingleBitmapAcrossDragAndRelease() {
        val bitmap: ImageBitmap = StubImageBitmap(100, 100)
        val uncovered = Color(0xFF223344)
        val picture = ResizingBackdropImage(bitmap, uncovered) { viewport ->
            androidx.compose.ui.geometry.Rect(0f, 0f, viewport.width.toFloat(), viewport.height.toFloat())
        }
        val collapsed = IntSize(1080, 700)
        val dragged = IntSize(1080, 1300)
        val settled = IntSize(1080, 1650)

        val idlePixels = FrostedBackdropPixels(bitmap, collapsed, inMotion = false, isImage = true, picture = picture, alwaysUsePicture = true)
        val dragPixels = FrostedBackdropPixels(bitmap, collapsed, inMotion = true, isImage = true, picture = picture, alwaysUsePicture = true)
        val releasePixels = FrostedBackdropPixels(bitmap, settled, inMotion = false, isImage = true, picture = picture, alwaysUsePicture = true)

        val l1 = idlePixels.layer(collapsed)
        val l2 = dragPixels.layer(dragged)
        val l3 = releasePixels.layer(settled)
        assertNotNull(l1)
        assertNotNull(l2)
        assertNotNull(l3)
        assertSame(bitmap, l1!!.image)
        assertSame(bitmap, l2!!.image)
        assertSame(bitmap, l3!!.image)
        assertEquals(700f, l1.frame.height, 0f)
        assertEquals(1300f, l2.frame.height, 0f)
        assertEquals(1650f, l3.frame.height, 0f)
        assertEquals(uncovered, l3.uncovered)
    }

    @Test fun preExpandedClipboardHostReportsVisibleCardTopInsteadOfFullHostHeight() {
        val decorHeight = 2780
        val bottomSpace = 96
        val collapsedCardHeight = 840
        val expandedCardHeight = 1800

        // 剪贴板刚打开、尚未回调新 bounds 时按预期收起高度推算顶线，不顶高宿主页。
        assertEquals(
            decorHeight - collapsedCardHeight - bottomSpace,
            clipboardPreExpandedTopPx(decorHeight, collapsedCardHeight, bottomSpace, card = null),
        )
        // 卡片实测与收起高度一致时直接报卡片顶边。
        val collapsedCard = Rect(0, 1844, 1264, 2684)
        assertEquals(
            1844,
            clipboardPreExpandedTopPx(decorHeight, collapsedCardHeight, bottomSpace, collapsedCard),
        )
        // 卡片高度过期（刚切到展开态但 bounds 仍是收起高）时回退到展开态推算顶线，避免误报旧顶线。
        assertEquals(
            decorHeight - expandedCardHeight - bottomSpace,
            clipboardPreExpandedTopPx(decorHeight, expandedCardHeight, bottomSpace, collapsedCard),
        )
        // 停稳于展开高度后报实测展开卡片顶边。
        val expandedCard = Rect(0, 884, 1264, 2684)
        assertEquals(
            884,
            clipboardPreExpandedTopPx(decorHeight, expandedCardHeight, bottomSpace, expandedCard),
        )
    }

    @Test fun flickReleaseUsesVelocityPreservingSpringWithoutOvershoot() = runTest {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(backgroundScope.coroutineContext + clock)
        val bounds = ClipboardPanelBounds(280, 640)
        val panel = ClipboardPanelExpansion(bounds, scope) {}
        assertEquals(640, panel.expandedHeight)

        panel.beginDrag(800f)
        panel.dragTo(740f) // 拉高 60dp 到 340dp
        assertEquals(340f, panel.height, 0.01f)
        panel.finishDrag(velocityY = -1200f)
        assertTrue("带速度松手应平滑过渡而非瞬跳", panel.isInMotion)
        assertEquals(640, panel.contentHeight)

        runCurrent()
        var maxSeen = 0f
        var frameNs = 0L
        repeat(45) {
            clock.sendFrame(frameNs)
            runCurrent()
            if (panel.height > maxSeen) maxSeen = panel.height
            assertTrue("临界阻尼弹簧不得越界超过 expanded: ${panel.height}", panel.height <= 640.01f)
            assertTrue("高度不得低于 collapsed: ${panel.height}", panel.height >= 279.99f)
            frameNs += 8_333_333L // 120Hz 帧间隔
        }
        assertEquals(640f, panel.height, 0.5f)
        assertFalse("归位完成后应退出运动态", panel.isInMotion)
        panel.dispose()
    }

    @Test fun slowSubDpReleaseSnapsCleanlyWithoutUnnecessaryAnimation() = runTest {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(backgroundScope.coroutineContext + clock)
        val panel = ClipboardPanelExpansion(ClipboardPanelBounds(200, 500), scope) {}
        panel.beginDrag(700f)
        panel.dragTo(549.7f) // height = 350.3f，pulled 约整为 350
        panel.finishDrag(velocityY = 0f, free = true)
        assertEquals(350f, panel.height, 0.01f)
        assertFalse("慢速停在 0.5dp 以内应直接落位不启多余动画", panel.isInMotion)
        panel.dispose()
    }
}
