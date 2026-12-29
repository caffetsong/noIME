package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.KeysConfigHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 数字键统一长按规范（2026-12-12）：
 * - 原地长按松手输出上标（`1`→`¹` … `9`→`⁹`、`0`→`⁰`）；
 * - 左右横滑选择同分子预组分数（`1`→`½…⅒`，`2`→`⅔ ⅖`，`3`→`¾ ⅗ ⅜`，`4`→`⅘`，`5`→`⅚ ⅝`，`7`→`⅞`，`0`→`↉`）；
 * - 数字行键面不画 `! @ #` 角标，点按照旧输入数字，上下滑照旧输入 Shift 符号。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-mdpi")
class NumberRowLongPressTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val typed = mutableListOf<String>()
    private val menus = mutableListOf<List<String>>()

    private fun show(keys: List<String> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "@")) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app)
        AppFonts.initialize(app)
        com.kingzcheung.xime.ui.theme.KeyboardThemes.initFromConfig(app)
        val widthPx = with(rule.density) { 400.dp.toPx() }
        val heightPx = with(rule.density) { 60.dp.toPx() }
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(numberRow = true),
                LocalLongPressMenuKeyboard provides { Rect(0f, 0f, widthPx, heightPx) },
            ) {
                MaterialTheme {
                    Box(Modifier.requiredSize(400.dp, 60.dp)) {
                        NumberKeyRow(
                            keys = keys,
                            splitAt = -1, splitGap = 0.dp,
                            keyBackgroundColor = Color.White, keyTextColor = Color.Black,
                            shadowEnabled = false, shadowElevation = 0.dp, shadowShapeRadius = 0.dp,
                            onInput = { typed += it },
                            onKeyPressDown = null, onKeyRelease = null,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            onSwipeStateChange = { state, _ -> if (state.isLongPress) menus += state.longPressItems },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun `digit keys match the authoritative superscript and fraction table`() {
        val expectedTable = mapOf(
            "1" to ("¹" to listOf("½", "⅓", "¼", "⅕", "⅙", "⅐", "⅛", "⅑", "⅒")),
            "2" to ("²" to listOf("⅔", "⅖")),
            "3" to ("³" to listOf("¾", "⅗", "⅜")),
            "4" to ("⁴" to listOf("⅘")),
            "5" to ("⁵" to listOf("⅚", "⅝")),
            "6" to ("⁶" to emptyList()),
            "7" to ("⁷" to listOf("⅞")),
            "8" to ("⁸" to emptyList()),
            "9" to ("⁹" to emptyList()),
            "0" to ("⁰" to listOf("↉")),
        )
        val expectedTenColOrder = mapOf(
            "1" to listOf("¹", "½", "⅓", "¼", "⅕", "⅙", "⅐", "⅛", "⅑", "⅒"),
            "2" to listOf("⅖", "²", "⅔"),
            "3" to listOf("⅗", "³", "¾", "⅜"),
            "4" to listOf("⁴", "⅘"),
            "5" to listOf("⅝", "⁵", "⅚"),
            "6" to listOf("⁶"),
            "7" to listOf("⅞", "⁷"),
            "8" to listOf("⁸"),
            "9" to listOf("⁹"),
            "0" to listOf("↉", "⁰"),
        )
        for ((digit, pair) in expectedTable) {
            assertEquals("上标默认项 $digit", pair.first, KeyLongPressCatalog.digitDefaultSuperscript(digit))
            assertEquals("预组分数列表 $digit", pair.second, KeyLongPressCatalog.digitFractions(digit))
            assertEquals("10 列排布顺序 $digit", expectedTenColOrder[digit], numberRowLongPressItems(digit))
        }
        // 自己加进数字行的符号、短语不弹数字分数菜单。
        assertNull(numberRowLongPressItems("@"))
        assertNull(numberRowLongPressItems("，"))
    }

    /** 他 12-14 数字行设计：右上角小字标长按默认出的上标；松手才输入，下滑离开这一行取消，滑回来照常选。 */
    @Test fun `corner shows the superscript and sliding down off the row cancels`() {
        show(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"))
        for (sup in listOf("¹", "³", "⁰"))
            assertTrue("键上标 $sup", rule.onAllNodesWithText(sup, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        val key3 = rule.onNodeWithTag("number-row-key:2", useUnmergedTree = true)
        val rowPx = with(rule.density) { 60.dp.toPx() }
        rule.mainClock.autoAdvance = false
        key3.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500L)
        key3.performTouchInput { moveTo(center + Offset(0f, rowPx)) }
        rule.mainClock.advanceTimeBy(50L)
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals("下滑出去松手什么都不打", emptyList<String>(), typed)

        rule.mainClock.autoAdvance = false
        key3.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500L)
        key3.performTouchInput { moveTo(center + Offset(0f, rowPx)) }
        rule.mainClock.advanceTimeBy(50L)
        key3.performTouchInput { moveTo(center) }
        rule.mainClock.advanceTimeBy(50L)
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals("滑回来照常选默认的上标", listOf("³"), typed)
    }

    @Test fun `number row draws no corner symbols`() {
        show()
        for (symbol in "!@#$%^&*()".map(Char::toString).filter { it != "@" })
            assertEquals("数字行不画 $symbol", 0, rule.onAllNodesWithText(symbol, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun `holding commits superscript in place, sliding picks fractions, and tap still enters digit`() {
        show(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"))
        val cellPx = with(rule.density) { 34.dp.toPx() }

        // 3 原地长按松手 → ³，菜单顺序严格为 ⅗ [³] ¾ ⅜。
        rule.onNodeWithTag("number-row-key:2", useUnmergedTree = true).performTouchInput { longClick(durationMillis = 700L) }
        rule.waitForIdle()
        assertTrue("长按 3 弹出 ⅗ ³ ¾ ⅜：$menus", menus.any { it == listOf("⅗", "³", "¾", "⅜") })
        assertEquals(listOf("³"), typed)

        // 3 长按后右滑 1 格 → ¾；左滑 1 格 → ⅗。
        typed.clear()
        rule.mainClock.autoAdvance = false
        val key3 = rule.onNodeWithTag("number-row-key:2", useUnmergedTree = true)
        key3.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500L)
        key3.performTouchInput { moveTo(center + Offset(cellPx, 0f)) }
        rule.mainClock.advanceTimeBy(50L)
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("¾"), typed)

        typed.clear()
        rule.mainClock.autoAdvance = false
        key3.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500L)
        key3.performTouchInput { moveTo(center + Offset(-cellPx, 0f)) }
        rule.mainClock.advanceTimeBy(50L)
        key3.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("⅗"), typed)

        // 1 原地松手 → ¹；0 原地松手 → ⁰，左滑 1 格 → ↉。
        typed.clear()
        rule.onNodeWithTag("number-row-key:0", useUnmergedTree = true).performTouchInput { longClick(durationMillis = 700L) }
        rule.onNodeWithTag("number-row-key:9", useUnmergedTree = true).performTouchInput { longClick(durationMillis = 700L) }
        rule.waitForIdle()
        assertEquals(listOf("¹", "⁰"), typed)

        typed.clear()
        val key0 = rule.onNodeWithTag("number-row-key:9", useUnmergedTree = true)
        rule.mainClock.autoAdvance = false
        key0.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500L)
        key0.performTouchInput { moveTo(center + Offset(-cellPx, 0f)) }
        rule.mainClock.advanceTimeBy(50L)
        key0.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(listOf("↉"), typed)

        // 点按 3 仍输入 3。
        typed.clear()
        key3.performTouchInput { down(center); advanceEventTime(60L); up() }
        rule.waitForIdle()
        assertEquals(listOf("3"), typed)
    }
}
