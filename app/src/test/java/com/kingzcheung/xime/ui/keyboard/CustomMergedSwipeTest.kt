package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.CustomMergedSwipe
import com.kingzcheung.xime.service.InputUIState
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.CustomKeyboardLayouts
import com.kingzcheung.xime.settings.DoublePinyinScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class CustomMergedSwipeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** #811：分别观察点按和选字母回调，在交给方案编码之前就能区分手势是否走错。 */
    @Test fun eighteenKeySwipeSelectsOneLetterWithoutTappingThePair() {
        AppFonts.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>())
        val layout = listOf("w", "r", "y", "o", "a", "d", "j", "c")
            .fold(CustomKeyboardLayout.fresh()) { board, key -> board.merge(key) }
        assertEquals(18, layout.typingRows().flatten().size)
        val pair = layout.mergedGroups.first { it == "we" }
        val actions = mutableListOf<String>()
        val swipes = mutableListOf<CustomMergedSwipe?>()
        rule.setContent {
            CompositionLocalProvider(
                LocalCustomLayout provides layout,
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                    fourteenLetterSwipe = true, fourteenLetterSwipeDp = 24f, uppercaseKeyLabels = true),
            ) {
                SwipeableKeyButton(
                    text = pair.uppercase(), letterGroup = pair,
                    onClick = { actions += "tap"; swipes += CustomMergedSwipe.take() },
                    onLetterSelection = { actions += it; swipes += CustomMergedSwipe.take() },
                    backgroundColor = Color.Black, textColor = Color.White,
                    modifier = Modifier.size(96.dp, 56.dp).testTag(pair),
                )
            }
        }
        rule.onNodeWithTag(pair, useUnmergedTree = true).performTouchInput {
            for (dx in listOf(-36, 0, 36, -12)) {
                down(center)
                if (dx != 0) moveTo(center + Offset(dx.dp.toPx(), 0f), delayMillis = 25)
                else advanceEventTime(25)
                up()
                advanceEventTime(25)
            }
        }
        rule.waitForIdle()
        assertEquals(listOf("w", "tap", "e", "tap"), actions)
        assertEquals(listOf(true, false, false, false), swipes.map { it != null })
        val swipe = checkNotNull(swipes.first())
        // 用旧版布局文件加载同一个键盘，全拼和双拼都应仅在引擎入口把 w 标为精确选择。
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val rows = layout.rows.joinToString("/") { it.joinToString(",") }
        val file = File(app.filesDir, "custom-keyboard-layouts.json")
        file.writeText("""[{"id":"${layout.id}","name":"18键","rows":"$rows"}]""")
        CustomKeyboardLayouts.load(app)
        val pinyin = InputUIState(currentSchemaId = layout.id)
        val double = pinyin.copy(currentSchemaId = DoublePinyinScheme.layoutVariantId("double_pinyin_flypy", layout.id))
        for (state in listOf(pinyin, double)) {
            assertEquals('w'.code or 0x40000000, swipe.exactKeyCode("w", false, state))
            assertNull(swipe.exactKeyCode("w", true, state))
            assertNull(swipe.exactKeyCode("w", false, state.copy(isAsciiMode = true)))
            assertNull(swipe.exactKeyCode("e", false, state))
        }
        assertNull(swipe.exactKeyCode("w", false, pinyin.copy(currentSchemaId = "pinyin_14jian")))
        assertNull(swipe.exactKeyCode("w", false, pinyin.copy(currentSchemaId = "rime_ice")))
    }

    @Test fun unconsumedOrRejectedSelectionCannotAffectTheNextKey() {
        val layout = CustomKeyboardLayout.fresh().merge("w")
        CustomMergedSwipe.dispatch(layout, "we", "w") { assertEquals("w", it) }
        assertNull(CustomMergedSwipe.take())
        CustomMergedSwipe.dispatch(layout, "we", "w") {
            checkNotNull(CustomMergedSwipe.take())
            assertNull(CustomMergedSwipe.take())
        }
        for ((pair, key) in listOf("WE" to "W", "we" to "e", "qw" to "q")) {
            CustomMergedSwipe.dispatch(layout, pair, key) {
                assertEquals(key, it)
                assertNull(CustomMergedSwipe.take())
            }
        }
    }

    /** #1257：合并键长按气泡选出键上第一个小写字母（如 we 选 w、sd 选 s、bn 选 b）必须附带精确字母标记。 */
    @Test fun longPressFirstLowercaseLetterAttachesExactSelection() {
        val layout = listOf("w", "r", "i", "s", "f", "j", "b")
            .fold(CustomKeyboardLayout.fresh()) { board, key -> board.merge(key) }
        for (pair in listOf("we", "rt", "io", "sd", "fg", "jk", "bn")) {
            val first = pair.first().toString()
            val second = pair.last().toString()
            var firstSwipe: CustomMergedSwipe? = null
            commitLongPressChoice(first, onCommitText = null, onKeyPress = { letter ->
                CustomMergedSwipe.dispatch(layout, pair, letter) {
                    firstSwipe = CustomMergedSwipe.take()
                }
            })
            checkNotNull(firstSwipe) { "$pair long-press '$first' must carry CustomMergedSwipe" }

            var secondSwipe: CustomMergedSwipe? = null
            commitLongPressChoice(second, onCommitText = null, onKeyPress = { letter ->
                CustomMergedSwipe.dispatch(layout, pair, letter) {
                    secondSwipe = CustomMergedSwipe.take()
                }
            })
            assertNull("$pair long-press '$second' does not need exact mask", secondSwipe)
        }
    }

    /** #1267：英文 26 键自定义全角角标在键帽展示与上屏时都必须保持全角，不被强制转成半角。 */
    @Test fun englishCustomFullWidthCornerSymbolIsNotForcedHalfWidth() {
        AppFonts.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>())
        val exactCommits = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardPunctuation provides KeyboardPunctuation(full = false, japanese = false, chinese = false),
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(
                    cornerSymbolInput = true, swipeUpHints = true, swipeDownHints = true),
                LocalKeyboardInputActions provides KeyboardInputActions(onCommitExactText = { exactCommits += it }),
            ) {
                val commitExact = LocalKeyboardInputActions.current.onCommitExactText!!
                SwipeableKeyButton(
                    text = "a", letterGroup = "a",
                    onClick = {},
                    backgroundColor = Color.Black, textColor = Color.White,
                    modifier = Modifier.size(48.dp, 56.dp).testTag("en-full-corner"),
                    swipeText = "《",
                    swipeUpKeyLabel = "《",
                    swipeDownKeyLabel = "，",
                    symbolInputText = "《",
                    symbolInputDownText = "，",
                    onSwipe = { commitExact("《") },
                    onSwipeDown = { commitExact("，") },
                )
            }
        }
        // 键帽直接展示全角「《」和「，」，不被转成「<」和「,」。
        rule.onNodeWithTag("en-full-corner", useUnmergedTree = true).assertExists()
        assertEquals(1, rule.onAllNodesWithText("《", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, rule.onAllNodesWithText("，", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("<", useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
