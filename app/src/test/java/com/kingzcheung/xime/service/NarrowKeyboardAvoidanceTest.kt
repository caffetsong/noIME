package com.kingzcheung.xime.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrowKeyboardAvoidanceTest {
    // 横屏 3200 宽，卡片靠右（截图里的位置）。
    private fun beside(editorLeft: Float, editorRight: Float, cardLeft: Int = 1660, cardRight: Int = 2960,
        width: Int = 3200, filled: Boolean = false) =
        narrowKeyboardLeavesEditorUncovered(cardLeft, cardRight, width, filled, editorLeft, editorRight)

    @Test
    fun smallWindowLeftOfCardIsNotPushed() {
        assertTrue(beside(250f, 800f))
        assertTrue(beside(250f, 1660f))
    }

    @Test
    fun editorRightOfCardIsNotPushed() {
        assertTrue(beside(2960f, 3150f))
    }

    @Test
    fun editorUnderTheCardStillAvoids() {
        assertFalse(beside(250f, 1661f))
        assertFalse(beside(1800f, 2400f))
        assertFalse(beside(2900f, 3150f))
    }

    @Test
    fun fullWidthEditorStillAvoids() {
        assertFalse(beside(0f, 3200f))
    }

    @Test
    fun fullWidthKeyboardKeepsTodaysBehaviour() {
        assertFalse(beside(250f, 800f, cardLeft = 0, cardRight = 3200))
    }

    @Test
    fun filledSidesKeepTodaysBehaviour() {
        assertFalse(beside(250f, 800f, filled = true))
    }

    @Test
    fun unusableEditorBoundsKeepTodaysBehaviour() {
        assertFalse(beside(800f, 800f))
        assertFalse(beside(Float.NaN, 800f))
        assertFalse(beside(250f, Float.POSITIVE_INFINITY))
    }
}

/** 12-14 平板分屏：键盘只在右边应用下面，左边应用不该被当成被盖住。 */
class ImeSideInsetsTest {
    // 平板 2800 宽，右边应用从 1008 起，卡片 1043..2786（截图里的位置）。
    @org.junit.Test
    fun narrowCardReportsOnlyItsOwnSpan() {
        org.junit.Assert.assertEquals(ImeSideInsets(1043, 14), imeSideInsets(2800, 1043, 2786, sidesFilled = false))
    }

    @org.junit.Test
    fun leftSplitWindowNoLongerIntersectsKeyboard() {
        val s = imeSideInsets(2800, 1043, 2786, sidesFilled = false)
        val keyboardLeft = s.left
        val keyboardRight = 2800 - s.right
        // 左边窗口 0..990：横向不相交，系统给它的键盘高度是 0。
        org.junit.Assert.assertTrue(990 <= keyboardLeft)
        // 右边窗口 1008..2800：照旧相交，照旧让键盘。
        org.junit.Assert.assertTrue(1008 < keyboardRight && 2800 > keyboardLeft)
    }

    @org.junit.Test
    fun fullWidthCardKeepsTodaysBehaviour() {
        org.junit.Assert.assertEquals(ImeSideInsets.NONE, imeSideInsets(2800, 0, 2800, sidesFilled = false))
    }

    @org.junit.Test
    fun filledSidesOrSideControlsKeepWholeWidth() {
        org.junit.Assert.assertEquals(ImeSideInsets.NONE, imeSideInsets(2800, 1043, 2786, sidesFilled = true))
    }

    @org.junit.Test
    fun badBoundsKeepTodaysBehaviour() {
        org.junit.Assert.assertEquals(ImeSideInsets.NONE, imeSideInsets(0, 10, 20, sidesFilled = false))
        org.junit.Assert.assertEquals(ImeSideInsets.NONE, imeSideInsets(2800, 900, 900, sidesFilled = false))
        org.junit.Assert.assertEquals(ImeSideInsets.NONE, imeSideInsets(2800, 2900, 3000, sidesFilled = false))
    }

    @org.junit.Test
    fun cardPartlyOffWindowIsClamped() {
        org.junit.Assert.assertEquals(ImeSideInsets(0, 300), imeSideInsets(2800, -50, 2500, sidesFilled = false))
    }
}
