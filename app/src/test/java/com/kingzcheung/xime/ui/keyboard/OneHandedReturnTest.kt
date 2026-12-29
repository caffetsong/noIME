package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-14 他：「Android 关掉单手模式后比例会占满整个屏幕宽度，在平板上极度丑陋，回复原来或者默认即可」。
 * 关单手一律回到开单手前的样子（宽度、偏移、分体、悬浮），没记过才回默认；手机、平板、横竖屏、折叠屏同一条规则。
 */
class OneHandedReturnTest {
    private val d = 2f

    /** 宽 [hostDp] 的窗口里，宽 [widthDp]（0 = 铺满）、偏移 [offsetDp] 的固定键盘在调节面板里的矩形（px）。 */
    private fun rect(hostDp: Int, widthDp: Int, offsetDp: Int = 0): ResizeRect {
        val w = resolvedFixedKeyboardWidth(hostDp, widthDp) * d
        val left = hostDp * d / 2f + offsetDp * d - w / 2f
        return ResizeRect(left, 500f, left + w, 1100f)
    }

    /** 开单手再关：回到开之前的宽度和位置，不拉满整宽。 */
    private fun roundTrip(hostDp: Int, widthDp: Int, offsetDp: Int, fold: KeyboardFold? = null) {
        val host = hostDp * d
        val before = rect(hostDp, widthDp, offsetDp)
        assertFalse("开之前不是单手", isOneHandedResizeRect(before, host, d, fold))
        val docked = oneHandedResizeToggleRect(before, host, d, 0, OneHandedSide.RIGHT, fold)
        assertNotNull("${hostDp}dp 放得下单手", docked)
        assertTrue(isOneHandedResizeRect(docked!!, host, d, fold))
        val back = oneHandedResizeToggleRect(docked, host, d, 0, OneHandedSide.RIGHT, fold,
            returnTo = OneHandedReturn(widthDp, offsetDp))!!
        assertEquals("${hostDp}dp 宽 $widthDp：左边回原处", before.left, back.left, 1f)
        assertEquals("${hostDp}dp 宽 $widthDp：右边回原处", before.right, back.right, 1f)
        assertEquals("高度、底边不动", docked.top, back.top, 0f)
        assertEquals(docked.bottom, back.bottom, 0f)
        assertFalse("关了就不是单手", isOneHandedResizeRect(back, host, d, fold))
    }

    @Test fun tabletNarrowKeyboardComesBackAfterOneHandedInBothOrientations() {
        roundTrip(hostDp = 800, widthDp = 600, offsetDp = 0)   // 平板竖屏，调窄居中
        roundTrip(hostDp = 1280, widthDp = 820, offsetDp = 0)  // 平板横屏
        roundTrip(hostDp = 1280, widthDp = 900, offsetDp = 60) // 偏一点但没贴边
    }

    @Test fun phoneAndFullWidthKeyboardStillComeBack() {
        roundTrip(hostDp = 412, widthDp = 0, offsetDp = 0)     // 手机默认铺满
        roundTrip(hostDp = 915, widthDp = 0, offsetDp = 0)     // 手机横屏
        roundTrip(hostDp = 800, widthDp = 0, offsetDp = 0)     // 平板没调过：默认就是铺满
    }

    @Test fun unfoldedFoldableComesBackToItsOwnWidth() {
        val fold = KeyboardFold(left = 420f, top = 0f, right = 421f, bottom = 900f,
            windowWidth = 841f, windowHeight = 900f, vertical = true, halfOpened = false)
        roundTrip(hostDp = 841, widthDp = 700, offsetDp = 0, fold = fold)
        roundTrip(hostDp = 841, widthDp = 0, offsetDp = 0, fold = fold)
    }

    @Test fun nothingRememberedFallsBackToDefaultFullWidth() {
        val host = 800 * d
        val docked = oneHandedResizeToggleRect(rect(800, 0), host, d, 0, OneHandedSide.LEFT, fold = null)!!
        val back = oneHandedResizeToggleRect(docked, host, d, 0, OneHandedSide.LEFT, fold = null)!!
        assertEquals(0f, back.left, 0.5f)
        assertEquals(host, back.right, 0.5f)
        assertEquals(OneHandedReturn.DEFAULT, resolveOneHandedReturn(null, false, null))
    }

    /** 进调节时本来不是单手：回到进调节那一刻；本来就是单手：回到开单手前记的；都没有：默认。 */
    @Test fun returnTargetPrefersEntryThenSavedThenDefault() {
        val entry = OneHandedReturn(600, 0, split = true, floating = false)
        val saved = OneHandedReturn(700, 0, floating = true)
        assertEquals(entry, resolveOneHandedReturn(entry, entryWasOneHanded = false, saved = saved))
        assertEquals(saved, resolveOneHandedReturn(entry, entryWasOneHanded = true, saved = saved))
        assertEquals(OneHandedReturn.DEFAULT, resolveOneHandedReturn(entry, entryWasOneHanded = true, saved = null))
    }

    /** 记录在这个窗口里还算单手（窗口变了、旧版本留下的）：同宽居中，关了就不能还是单手。 */
    @Test fun staleDockedRecordIsCentredInsteadOfStayingOneHanded() {
        assertEquals(330 to 0, oneHandedReturnFixedGeometry(412, OneHandedReturn(330, 41), fold = null))
        assertNotNull(oneHandedDockedWidth(412, 330, 41, fold = null))
        assertEquals(600 to 0, oneHandedReturnFixedGeometry(800, OneHandedReturn(600, 0), fold = null))
        assertEquals(900 to 60, oneHandedReturnFixedGeometry(1280, OneHandedReturn(900, 60), fold = null))
        assertEquals(0 to 0, oneHandedReturnFixedGeometry(1280, OneHandedReturn.DEFAULT, fold = null))
    }

    /** 服务判断「现在是不是单手」和调节面板判断同一条规则。 */
    @Test fun dockedWidthAgreesWithResizePanelRule() {
        for (host in listOf(412, 800, 1280)) for (w in listOf(0, 300, 330, 600, 900)) for (x in listOf(-500, -41, 0, 41, 60, 500)) {
            val r = rect(host, w, x.coerceIn(-((host - resolvedFixedKeyboardWidth(host, w)) / 2), (host - resolvedFixedKeyboardWidth(host, w)) / 2))
            val docked = oneHandedDockedWidth(host, w, x, fold = null) != null
            assertEquals("host=$host w=$w x=$x", isOneHandedResizeRect(r, host * d, d, fold = null), docked)
        }
        assertNull(oneHandedDockedWidth(0, 300, 0, fold = null))
    }
}
