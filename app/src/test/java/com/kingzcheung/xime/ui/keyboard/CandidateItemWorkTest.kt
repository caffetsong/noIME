package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "zh-rCN-w600dp-h420dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CandidateItemWorkTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val sentence = "明天开会讨论输入法"
    private val edit = SentenceCandidateHighlight(sentence, 2, 4)

    @Test fun onlyAnInteractiveSentenceWithAHandlerNeedsHitTesting() {
        assertEquals(CandidatePrimaryMode.EDITABLE, candidatePrimaryMode(sentence, 0, true, true, null))
        assertEquals(CandidatePrimaryMode.PLAIN, candidatePrimaryMode(sentence, 0, false, true, null))
        assertEquals(CandidatePrimaryMode.PLAIN, candidatePrimaryMode("", 0, true, true, null))
        assertEquals(CandidatePrimaryMode.PLAIN, candidatePrimaryMode(sentence, 0, true, false, null))
        assertEquals(CandidatePrimaryMode.PLAIN, candidatePrimaryMode(sentence, 1, true, false, edit))
        assertEquals(CandidatePrimaryMode.HIGHLIGHT, candidatePrimaryMode("1 $sentence", 0, true, false, edit))
        assertEquals(CandidatePrimaryMode.PLAIN, candidatePrimaryMode("明天开会", 0, true, false, edit))
    }

    @Test fun plainAndHighlightedTextKeepGeometryAndAccessibleActions() {
        val active = mutableStateOf<SentenceCandidateHighlight?>(null)
        var clicks = 0
        var menus = 0
        rule.setContent {
            CompositionLocalProvider(LocalSentenceCandidateHighlight provides active.value) {
                CandidateItem(sentence, 0, { clicks++ }, Color.Black, isSelected = true, onLongClick = { menus++ })
            }
        }
        fun layout(): TextLayoutResult {
            val results = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(sentence, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.single()
        }
        val plain = layout()
        assertTrue(plain.layoutInput.text.spanStyles.isEmpty())
        rule.onNodeWithText(sentence).assertIsSelected().performClick()
            .performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        rule.runOnIdle { active.value = edit }
        val marked = layout()
        assertEquals(plain.size, marked.size)
        assertEquals(plain.firstBaseline, marked.firstBaseline, 0f)
        assertEquals(plain.layoutInput.style.color, marked.layoutInput.style.color)
        assertEquals(listOf(2 to 4), marked.layoutInput.text.spanStyles.map { it.start to it.end })
        rule.onNodeWithText(sentence).assertIsSelected().performClick()
            .performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        rule.runOnIdle { active.value = null }
        assertEquals(plain.size, layout().size)
        assertEquals(2, clicks)
        assertEquals(2, menus)
    }

    /** #1217：读屏把每个候选都念成「单选按钮，未选中」。候选是普通按钮，只有高亮的那个说明已选中。 */
    @Test fun screenReadersHearAButtonNotARadioButton() {
        rule.setContent {
            androidx.compose.foundation.layout.Row {
                CandidateItem("张", 0, {}, Color.Black, isSelected = true)
                CandidateItem("章", 1, {}, Color.Black)
            }
        }
        fun info(text: String): android.view.accessibility.AccessibilityNodeInfo {
            val node = rule.onNodeWithText(text).fetchSemanticsNode()
            assertEquals(androidx.compose.ui.semantics.Role.Button, node.config[androidx.compose.ui.semantics.SemanticsProperties.Role])
            val view = (node.root as androidx.compose.ui.platform.ViewRootForTest).view
            return rule.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(node.id)!! }
        }
        // 能勾选的才会念「单选按钮，未选中」。
        assertTrue(!info("章").isCheckable)
        assertTrue(info("章").isClickable)
        assertTrue(info("张").isClickable)
    }
}
