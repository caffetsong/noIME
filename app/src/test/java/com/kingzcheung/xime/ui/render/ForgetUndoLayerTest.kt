package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.rime.UNDOABLE_FORGET_RESULTS
import com.kingzcheung.xime.ui.keyboard.KeyboardForgetUndoLayer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 长按删除候选后的「撤销」一行（12-07）：写着删了什么，点「撤销」只调一次放回；什么都没改的结果不给撤销。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ForgetUndoLayerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun showsWhatWasForgottenAndUndoesOnTap() {
        var undone = 0
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                KeyboardForgetUndoLayer("已忘记「银行」，以后再选会重新学习", Color.Black, Color.White, onUndo = { undone++ })
            }
        }
        rule.onNodeWithText("已忘记「银行」，以后再选会重新学习").assertIsDisplayed()
        rule.onNodeWithTag("forget-undo-action").performClick()
        assertEquals(1, undone)
    }

    /** 12-11：左右滑走都收起；上下滑不算。 */
    @Test fun leftSwipeDismissesTheRow() = assertSwipeDismisses { swipeLeft() }

    @Test fun rightSwipeDismissesTheRow() = assertSwipeDismisses { swipeRight() }

    @Test fun verticalSwipeLeavesTheRowAlone() {
        var dismissed = 0
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                KeyboardForgetUndoLayer("已忘记「银行」", Color.Black, Color.White, onUndo = {}, onDismiss = { dismissed++ })
            }
        }
        rule.onNodeWithTag("forget-undo").performTouchInput { swipeUp() }
        assertEquals(0, dismissed)
    }

    private fun assertSwipeDismisses(swipe: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
        var dismissed = 0
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                KeyboardForgetUndoLayer("已忘记「银行」", Color.Black, Color.White, onUndo = {}, onDismiss = { dismissed++ })
            }
        }
        rule.onNodeWithTag("forget-undo").performTouchInput(swipe)
        assertEquals(1, dismissed)
    }

    @Test fun noUndoButtonWithoutAHandler() {
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                KeyboardForgetUndoLayer("已忘记「银行」", Color.Black, Color.White, null)
            }
        }
        rule.onNodeWithTag("forget-undo").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("撤销").fetchSemanticsNodes().isEmpty())
    }

    @Test fun onlyResultsThatChangedSomethingCanBeUndone() {
        assertEquals(setOf(1, 3, 4, 5, 6), UNDOABLE_FORGET_RESULTS)
        assertFalse(0 in UNDOABLE_FORGET_RESULTS)
        assertFalse(2 in UNDOABLE_FORGET_RESULTS)
    }
}
