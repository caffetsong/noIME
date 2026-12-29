package com.kingzcheung.xime.keyboard

import androidx.compose.material.icons.outlined.Gesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 工具栏/菜单里能同时出现的两个按钮，图标不能一样（用户 12-14「滑行输入和手写的图标完全一样」：
 * 两个都用了 Material 的 Gesture 波浪线，看图标分不出是哪个功能）。
 * 规矩：手写一律用笔（Material Draw），滑行保留原来的 Gesture 波浪线（他 12-18：滑行原来那张好看，只要手写和它分开，
 * 不要 12-14 换上的划过三个键的轨迹图）。新加按钮撞了图标，这里会失败。
 */
class ToolbarIconDistinctTest {
    /**
     * 允许同图标的组，每组写清为什么不会同时出现：
     * 九键拂动只在九键、14 键滑选只在 14 键出现（LayoutGestureMenuItems），一个布局里最多只有其中一个。
     */
    private val sameIconAllowed: List<Set<ToolbarButton>> = listOf(
        setOf(ToolbarButton.T9_FLICK, ToolbarButton.FOURTEEN_SWIPE),
    )

    @Test fun handwritingAndGlideLookDifferent() {
        assertNotEquals(ToolbarButton.HANDWRITING_LOOKUP.icon.name, ToolbarButton.GLIDE.icon.name)
        assertEquals(androidx.compose.material.icons.Icons.Outlined.Gesture.name, ToolbarButton.GLIDE.icon.name)
    }

    @Test fun noTwoButtonsShareAnIconUnlessListed() {
        val clashes = ToolbarButton.entries.groupBy { it.icon.name }.values
            .filter { it.size > 1 }.map { it.toSet() }
            .filter { group -> sameIconAllowed.none { it == group } }
        assertEquals("这些按钮图标一样，换一个或在 sameIconAllowed 里写明为什么不会同时出现：$clashes",
            emptyList<Set<ToolbarButton>>(), clashes)
    }
}
