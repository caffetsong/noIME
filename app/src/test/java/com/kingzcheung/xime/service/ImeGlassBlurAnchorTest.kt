package com.kingzcheung.xime.service

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImeGlassBlurAnchorTest {
    @Test fun `blur follows the keyboard when the IME window grows at the top without a new report`() {
        // Status bar hidden: the window gains 96 px at the top, the keyboard stays put on screen,
        // so it moves 96 px down inside the window. The stale bounds must move with it.
        assertEquals(IntOffset(0, 96), blurAnchorShift(IntOffset(0, 1200), IntOffset(0, 1296)))
        // Window shrinks again: blur moves back up.
        assertEquals(IntOffset(0, -96), blurAnchorShift(IntOffset(0, 1296), IntOffset(0, 1200)))
    }

    @Test fun `unchanged anchor or unknown origin keeps bounds as reported`() {
        assertEquals(IntOffset.Zero, blurAnchorShift(IntOffset(0, 1200), IntOffset(0, 1200)))
        assertEquals(IntOffset.Zero, blurAnchorShift(null, IntOffset(0, 1200)))
        assertEquals(IntOffset.Zero, blurAnchorShift(IntOffset(0, 1200), null))
    }

    @Test fun `popup window coordinates map 1 to 1 to IME blur window and shift with getLocationInWindow`() {
        // Compose PopupPositionProvider reports bounds relative to getWindowVisibleDisplayFrame (already IME-window local).
        val popupBounds = androidx.compose.ui.unit.IntRect(532, 755, 593, 821)
        val rect = com.kingzcheung.xime.ui.keyboard.popupWindowBounds(popupBounds)
        assertEquals(532, rect.left)
        assertEquals(755, rect.top)
        assertEquals(593, rect.right)
        assertEquals(821, rect.bottom)

        // When a 45 px status bar hides, the IME window expands upward by 45 px so the keyboard view's
        // locationInWindow y shifts from 831 to 876 (+45) until Compose re-measures.
        val shiftWhenStatusHides = blurAnchorShift(IntOffset(0, 831), IntOffset(0, 876))
        assertEquals(IntOffset(0, 45), shiftWhenStatusHides)
        assertEquals(800, rect.top + shiftWhenStatusHides.y)
    }

    @Test fun `aosp blur corner radius preserves rounded corners instead of dropping mixed radii to zero`() {
        // Top-only rounded fixed keyboard: must keep 48 px instead of GradientDrawable.cornerRadii dropping Outline to MODE_PATH (0 px).
        assertEquals(48f, aospBlurCornerRadius(48f, floatArrayOf(48f, 48f, 48f, 48f, 0f, 0f, 0f, 0f)), 0.01f)
        // Bottom-only rounded fixed keyboard (#1053): must keep 48 px even when cornerRadiusPx fallback was 0 px.
        assertEquals(48f, aospBlurCornerRadius(0f, floatArrayOf(0f, 0f, 0f, 0f, 48f, 48f, 48f, 48f)), 0.01f)
        // Floating / all-rounded keyboard while top-line preedit squares top-left corner: must keep 48 px on remaining corners.
        assertEquals(48f, aospBlurCornerRadius(48f, floatArrayOf(0f, 0f, 48f, 48f, 48f, 48f, 48f, 48f)), 0.01f)
        // Explicitly all-square radii stay 0 px.
        assertEquals(0f, aospBlurCornerRadius(48f, FloatArray(8)), 0.01f)
        // Null radii use uniform cornerRadiusPx.
        assertEquals(32f, aospBlurCornerRadius(32f, null), 0.01f)
    }

    @Test fun `flush equal-width navigation strip merges into keyboard blur rect`() {
        val card = IntRect(0, 1400, 1080, 2260)
        val nav = IntRect(0, 2260, 1080, 2340)
        val merged = mergeFlushNavigationBlur(card, IntOffset(0, 100), nav, IntOffset(0, 100))
        assertEquals(IntRect(0, 1400, 1080, 2340), merged)

        // Anchor shift between card and nav measurement is aligned before checking flushness.
        val shiftedNav = IntRect(0, 2215, 1080, 2295)
        val mergedShifted = mergeFlushNavigationBlur(card, IntOffset(0, 145), shiftedNav, IntOffset(0, 100))
        assertEquals(IntRect(0, 1400, 1080, 2340), mergedShifted)

        // Different width (e.g. narrow card over full-width nav) does not merge.
        assertNull(mergeFlushNavigationBlur(IntRect(100, 1400, 980, 2260), IntOffset.Zero, nav, IntOffset.Zero))
        // Separated rect does not merge.
        assertNull(mergeFlushNavigationBlur(card, IntOffset.Zero, IntRect(0, 2280, 1080, 2340), IntOffset.Zero))
    }
}
