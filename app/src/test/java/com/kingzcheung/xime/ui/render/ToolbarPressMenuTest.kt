package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.cancel
import androidx.compose.ui.test.down
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.PressMenuOptions
import com.kingzcheung.xime.keyboard.ToolbarPressMenu
import com.kingzcheung.xime.ui.keyboard.KeyboardPopupBack
import com.kingzcheung.xime.ui.keyboard.TOOLBAR_MENU_HAND_OFF_MARGIN_MS
import com.kingzcheung.xime.ui.keyboard.TOOLBAR_REORDER_HOLD_MS
import com.kingzcheung.xime.ui.keyboard.ToolbarPressMenuGate
import com.kingzcheung.xime.ui.keyboard.ToolbarPressMenuState
import com.kingzcheung.xime.ui.keyboard.toolbarPressMenu
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 工具栏按住弹出的列表（现在只有翻译的目标语言）：
 * - 点按照旧是点按；手指不动按满时列表在拖动排序之前收起交还（排序是工具栏按住的老规矩）。
 * - 12-14 他：「我弹出菜单 我下滑了之后我松手…不能取消…滑到别的地方也没法取消」→
 *   滑出列表松手、按返回、系统取消这次按压，都什么都不选。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ToolbarPressMenuTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val state = ToolbarPressMenuState()
    private val events = mutableListOf<String>()
    private var buttonPx = 0f

    @After fun closeGate() {
        ToolbarPressMenuGate.open = false
        while (KeyboardPopupBack.dismissTop()) Unit
    }

    private fun open(handOff: Long? = TOOLBAR_REORDER_HOLD_MS - TOOLBAR_MENU_HAND_OFF_MARGIN_MS) {
        rule.setContent {
            val scope = rememberCoroutineScope()
            val source = remember { MutableInteractionSource() }
            Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) {
                Box(Modifier.size(48.dp).testTag("button").toolbarPressMenu(
                    { ToolbarPressMenu(load = { PressMenuOptions("k", "t", listOf("a", "b"), null) },
                        onChoose = { _, option -> events += "choose:$option" }) },
                    state, source, scope, onLongPress = { events += "long" }, onClick = { events += "click" },
                    handOffAfterMillis = handOff))
            }
        }
        rule.waitForIdle()
        buttonPx = with(rule.density) { 48.dp.toPx() }
        rule.mainClock.autoAdvance = false
    }

    /** 按住到列表打开，再把两行放在按钮正下方（真机上由弹窗报位置；测试里没有弹窗窗口，直接填）。 */
    private fun holdUntilListOpens() {
        rule.onNodeWithTag("button").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(800L)
        assertTrue("list opens at the long-press time", state.open)
        assertNotNull("options loaded", state.options)
        for (i in 0..1) state.rows[i] = Rect(state.origin + Offset(0f, buttonPx + i * 40f), Size(buttonPx, 40f))
    }

    /** 第 i 行中间（按钮坐标）。 */
    private fun row(i: Int) = Offset(buttonPx / 2, buttonPx + i * 40f + 20f)

    @Test fun releaseOnARowPicksIt() {
        open()
        holdUntilListOpens()
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(1)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long", "choose:b"), events)
        assertFalse(state.open)
    }

    @Test fun slidingDownPastTheListAndReleasingCancels() {
        open()
        holdUntilListOpens()
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(1)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { moveTo(Offset(buttonPx / 2, buttonPx + 400f)) }
        rule.mainClock.advanceTimeBy(50L)
        assertNull("nothing pointed at once outside the list", state.highlighted)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long"), events)
    }

    @Test fun slidingSidewaysOrBackToTheButtonCancels() {
        open()
        holdUntilListOpens()
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(0)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { moveTo(Offset(buttonPx * 3, buttonPx + 20f)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { moveTo(center) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long"), events)
    }

    @Test fun backClosesTheListAndReleaseThenPicksNothing() {
        open()
        holdUntilListOpens()
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(1)) }
        rule.mainClock.advanceTimeBy(50L)
        assertTrue(KeyboardPopupBack.hasOpen)
        assertTrue("back is taken by the list", KeyboardPopupBack.dismissTop())
        rule.mainClock.advanceTimeBy(16L)
        assertFalse("list gone right away", state.open)
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(0)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long"), events)
        assertFalse(KeyboardPopupBack.hasOpen)
    }

    @Test fun systemCancelPicksNothing() {
        open()
        holdUntilListOpens()
        rule.onNodeWithTag("button").performTouchInput { moveTo(row(1)) }
        rule.mainClock.advanceTimeBy(50L)
        rule.onNodeWithTag("button").performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long"), events)
        assertFalse(state.open)
        assertFalse(KeyboardPopupBack.hasOpen)
    }

    @Test fun stillHoldClosesTheListBeforeReorderStarts() {
        open()
        rule.onNodeWithTag("button").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(800L)
        assertTrue(state.open)
        assertTrue(ToolbarPressMenuGate.open)
        // 排序在 TOOLBAR_REORDER_HOLD_MS 开始：那时列表和门都要已经关上。
        rule.mainClock.advanceTimeBy(TOOLBAR_REORDER_HOLD_MS - 800L - 20L)
        assertFalse("list hands the hold back before reorder", state.open)
        assertFalse(ToolbarPressMenuGate.open)
        assertFalse(KeyboardPopupBack.hasOpen)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("long"), events)
    }

    @Test fun tapIsStillATap() {
        open()
        rule.onNodeWithTag("button").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(80L)
        rule.onNodeWithTag("button").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        assertEquals(listOf("click"), events)
        assertFalse(state.open)
    }
}
