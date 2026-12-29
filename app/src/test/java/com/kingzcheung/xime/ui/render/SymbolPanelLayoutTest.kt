package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.ui.keyboard.SymbolKeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 他 12-04 选的三星式：符号区右边一列从上到下 删除、锁定、空格，回车在右下角；
 * 锁定 = 设置里的「选完符号自动返回」；括号单个、成对都有。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
class SymbolPanelLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val context: Application get() = ApplicationProvider.getApplicationContext()

    private fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun tap(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { down(center); up() }

    private fun show(actions: MutableList<String>, backs: IntArray = IntArray(1), heightDp: Int = 260) {
        com.kingzcheung.xime.ui.keyboard.AppFonts.initialize(rule.activity)
        rule.setContent {
            MaterialTheme {
                SymbolKeyboardLayout(onSelect = { actions += it }, onSelectExact = { actions += "exact:$it" },
                    onBack = { backs[0]++ }, onNumber = {},
                    backgroundColor = Color(0xFFE9EBEF), textColor = Color.Black, accentColor = Color(0xFF3D7BFF),
                    keyBgColor = Color.White, modifier = Modifier.size(420.dp, heightDp.dp).testTag("symbols"))
            }
        }
    }

    @Test fun rightColumnIsDeleteLockSpaceAndEnterIsBottomRight() {
        SettingsPreferences.setSymbolReturnAfterPickEnabled(context, false)
        val actions = mutableListOf<String>()
        show(actions)
        val panel = bounds("symbols")
        val column = listOf("symbol-delete", "symbol-lock", "symbol-space").map { bounds(it) }
        val enter = bounds("symbol-enter")
        // 三个键上下排、和前三排符号对齐，都贴右边（和回车同一条右边线，外面只留键盘两侧的留白），比符号格窄一点。
        val gutter = with(rule.density) { 12.dp.toPx() }
        val firstOfRows = listOf("，", "“”", "；").map { bounds("symbol-key:$it") }
        column.zip(firstOfRows).forEach { (key, row) ->
            assertEquals(row.top, key.top, 1f)
            assertEquals(row.height, key.height, 1f)
            assertEquals(enter.right, key.right, 2f)
            assertTrue("贴右边", panel.right - key.right in 0f..gutter)
            assertTrue("功能键比符号格窄", key.width < row.width)
        }
        // 每排 6 个符号都在功能列左边。
        val endOfRow = bounds("symbol-key:：")
        assertTrue(endOfRow.right <= column[0].left + 1f)
        assertTrue("回车贴右边", panel.right - enter.right in 0f..gutter)
        assertTrue("回车在空格下面", enter.top >= column[2].bottom - 1f)

        tap("symbol-enter")
        tap("symbol-space")
        tap("symbol-delete")
        rule.runOnIdle { assertEquals(listOf("enter", "space", "delete"), actions) }
    }

    @Test fun shortPanelKeepsAllThreeFunctionKeysReachable() {
        val actions = mutableListOf<String>()
        show(actions, heightDp = 128)
        val column = listOf("symbol-delete", "symbol-lock", "symbol-space").map { bounds(it) }
        assertTrue(column.first().height > 0f)
        column.forEach { assertEquals(column.first().height, it.height, 1f) }
        assertTrue(column.last().bottom <= bounds("symbol-enter").top + 1f)
        tap("symbol-space")
        rule.runOnIdle { assertEquals(listOf("space"), actions) }
    }

    @Test fun rightColumnStaysPutWhileTheSymbolsScroll() {
        show(mutableListOf())
        val before = listOf("symbol-delete", "symbol-lock", "symbol-space").map { bounds(it) }
        rule.onNodeWithTag("symbol-grid:common").performScrollToNode(hasTestTag("symbol-key:℃"))
        assertEquals(before, listOf("symbol-delete", "symbol-lock", "symbol-space").map { bounds(it) })
    }

    @Test fun pairKeyAndSingleHalvesAreSeparateKeys() {
        val actions = mutableListOf<String>()
        show(actions)
        for (key in listOf("（）", "（", "）")) tap("symbol-key:$key")
        rule.runOnIdle { assertEquals(listOf("（）", "（", "）"), actions) }
    }

    /** 锁着（默认）点完留在符号页；点一下锁定键打开后点一个符号就回打字键盘，存进同一个设置。 */
    @Test fun lockKeyTogglesReturnAfterPick() {
        SettingsPreferences.setSymbolReturnAfterPickEnabled(context, false)
        val backs = IntArray(1)
        show(mutableListOf(), backs)
        tap("symbol-key:，")
        rule.runOnIdle { assertEquals(0, backs[0]) }

        tap("symbol-lock")
        rule.runOnIdle { assertTrue(SettingsPreferences.isSymbolReturnAfterPickEnabled(context)) }
        tap("symbol-key:。")
        rule.runOnIdle { assertEquals(1, backs[0]) }

        tap("symbol-lock")
        rule.runOnIdle { assertFalse(SettingsPreferences.isSymbolReturnAfterPickEnabled(context)) }
    }

    /** 横滑符号页切到屏幕外的分类时，底栏分类菜单跟着滑进来；滑回常用页时也跟着滑回去。 */
    @Test fun swipingPagesScrollsCategoryTabIntoView() {
        show(mutableListOf())
        val strip = bounds("symbol-category-strip")
        val panel = bounds("symbols")
        val y = panel.height * 0.35f
        val rightX = panel.width * 0.7f
        val leftX = panel.width * 0.1f
        // 0=common, 1=recent, 2=punctuation, 3=english, 4=mathematical, 5=greekAlphabet
        repeat(5) {
            rule.onNodeWithTag("symbols", useUnmergedTree = true).performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(rightX, y),
                    end = androidx.compose.ui.geometry.Offset(leftX, y),
                )
            }
            rule.waitForIdle()
        }
        val selectedForward = rule.onAllNodes(isSelected(), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        val forwardLeft = selectedForward.positionInRoot.x
        val forwardRight = forwardLeft + selectedForward.size.width
        assertTrue("横滑后选中分类超出左边界: $forwardLeft < ${strip.left}", forwardLeft >= strip.left - 1f)
        assertTrue("横滑后选中分类超出右边界: $forwardRight > ${strip.right}", forwardRight <= strip.right + 1f)
        val greek = rule.onNodeWithTag("symbol-category:greekAlphabet", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(selectedForward.id, greek.id)

        repeat(5) {
            rule.onNodeWithTag("symbols", useUnmergedTree = true).performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(leftX, y),
                    end = androidx.compose.ui.geometry.Offset(rightX, y),
                )
            }
            rule.waitForIdle()
        }
        val common = rule.onNodeWithTag("symbol-category:common", useUnmergedTree = true).fetchSemanticsNode()
        val commonLeft = common.positionInRoot.x
        val commonRight = commonLeft + common.size.width
        assertTrue("滑回常用后左边界超出: $commonLeft < ${strip.left}", commonLeft >= strip.left - 1f)
        assertTrue("滑回常用后右边界超出: $commonRight > ${strip.right}", commonRight <= strip.right + 1f)
    }
}
