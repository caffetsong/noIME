package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 工具栏按住弹出的列表：按住滑动时指着哪一行。
 * 12-14 他：「我弹出菜单 我下滑了之后我松手…不能取消…滑到别的地方也没法取消」→ 只有压在某一行上才算指着它，
 * 滑出列表（上下左右哪边都一样）就什么都不指，这时松手 = 取消。
 */
class OptionMenuSelectionTest {
    private val rows = (0 until 4).map { Rect(100f, 200f + it * 40f, 260f, 240f + it * 40f) }

    @Test fun pointerOnARowPicksIt() {
        assertEquals(0, optionMenuSelection(rows, Offset(150f, 210f), null))
        assertEquals(2, optionMenuSelection(rows, Offset(150f, 285f), null))
        assertEquals(3, optionMenuSelection(rows, Offset(259f, 359f), 1))
    }

    @Test fun releasingBeforeEnteringTheListPicksNothing() {
        // 手指还在工具栏按钮上（列表上面）
        assertNull(optionMenuSelection(rows, Offset(150f, 150f), null))
        assertNull(optionMenuSelection(rows, Offset(50f, 250f), null))
    }

    @Test fun slidingOutAfterEnteringCancels() {
        // 往下滑出底边：原来算最后一行（最后一格是「设置」，一松手就进设置），现在什么都不选。
        assertNull(optionMenuSelection(rows, Offset(150f, 900f), 1))
        assertNull(optionMenuSelection(rows, Offset(150f, 360f), 3))
        // 往上滑回按钮上、往左右滑出去：都取消。
        assertNull(optionMenuSelection(rows, Offset(150f, 100f), 2))
        assertNull(optionMenuSelection(rows, Offset(400f, 250f), 1))
        assertNull(optionMenuSelection(rows, Offset(99f, 250f), 1))
    }

    @Test fun slidingBackIntoTheListPicksAgain() {
        assertNull(optionMenuSelection(rows, Offset(150f, 900f), 1))
        assertEquals(1, optionMenuSelection(rows, Offset(150f, 250f), null))
    }

    @Test fun rowsNotLaidOutYetPickNothing() {
        assertNull(optionMenuSelection(emptyList(), Offset(150f, 210f), null))
    }
}
