package com.kingzcheung.xime.service

import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #1056 / #989：系统给的规格是 min 110x110、max 2213x110（44dp），候选栏高 50dp 时 inflate 高 125 → 系统抛异常、输入法崩。
 * 这里锁住：给系统的宽高总在规格里（WRAP_CONTENT 除外，系统本来就收）。
 */
class InlineSuggestionSizeTest {
    @Test fun `height taller than the spec is clamped to the spec`() {
        assertEquals(110, fitInlineSuggestionSide(125, 110, 110))
        assertEquals(110, fitInlineSuggestionSide(88, 110, 110))
    }

    @Test fun `width narrower or wider than the spec is clamped`() {
        assertEquals(110, fitInlineSuggestionSide(60, 110, 2213))
        assertEquals(2213, fitInlineSuggestionSide(2600, 110, 2213))
        assertEquals(900, fitInlineSuggestionSide(900, 110, 2213))
    }

    @Test fun `wrap content passes through and a reversed spec falls back to min`() {
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, fitInlineSuggestionSide(ViewGroup.LayoutParams.WRAP_CONTENT, 110, 2213))
        assertEquals(110, fitInlineSuggestionSide(300, 110, 50))
    }

    @Test fun `every candidate bar height from 32 to 80 dp at common densities fits the 44 dp spec`() {
        for (density in listOf(1.5f, 2f, 2.5f, 2.75f, 3f, 3.5f)) {
            val spec = (44 * density).toInt()
            for (barDp in 32..80) {
                val fitted = fitInlineSuggestionSide((barDp * density).toInt(), spec, spec)
                assertEquals("density $density bar $barDp", spec, fitted)
            }
        }
    }
}
