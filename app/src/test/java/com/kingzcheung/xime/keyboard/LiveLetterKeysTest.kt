package com.kingzcheung.xime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveLetterKeysTest {
    /** 键距按「一个键连同空隙」算：画出来 80 宽、隔 100 一个键时，正左右挨着的两个键相隔 1.0，不是 1.25（12-14 平板 thr）。 */
    @Test fun distanceIsInKeyPitchNotDrawnWidth() {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val keys = buildMap {
            rows.forEachIndexed { r, text -> text.forEachIndexed { c, ch -> put(ch, LetterKeyRect(c * 100f + r * 50f, r * 120f, 80f, 100f)) } }
        }
        LiveLetterKeys.publish(keys)
        assertEquals(1.0f, LiveLetterKeys.distance('r', 'e')!!, 0.001f)
        assertEquals(1.0f, LiveLetterKeys.distance('m', 'n')!!, 0.001f)
        // f–t：横 0.5、竖 1.2 个键距。
        assertEquals(kotlin.math.hypot(0.5f, 1.2f), LiveLetterKeys.distance('f', 't')!!, 0.001f)
    }

    /** 分体键盘中间的大空隙不影响单位（取中位数）。 */
    @Test fun splitGapDoesNotChangeTheUnit() {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val keys = buildMap {
            rows.forEachIndexed { r, text -> text.forEachIndexed { c, ch ->
                put(ch, LetterKeyRect(c * 100f + r * 50f + (if (c >= 5) 400f else 0f), r * 120f, 80f, 100f)) } }
        }
        LiveLetterKeys.publish(keys)
        assertEquals(1.0f, LiveLetterKeys.distance('q', 'w')!!, 0.001f)
    }
}
