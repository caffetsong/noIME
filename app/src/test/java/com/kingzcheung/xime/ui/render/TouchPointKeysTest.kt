package com.kingzcheung.xime.ui.render

import android.app.Application
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.keyboard.LiveMergedKeys
import com.kingzcheung.xime.keyboard.LiveTouch
import com.kingzcheung.xime.rime.T9InputController
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.ui.keyboard.AppFonts
import com.kingzcheung.xime.ui.keyboard.KeyboardCallbacks
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardView
import com.kingzcheung.xime.ui.keyboard.LocalKeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.PreeditEditCallbacks
import com.kingzcheung.xime.ui.keyboard.T9KeyboardLayout
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 九键、14 键画出来以后真的按一下，交给引擎的落点对不对（12-22）：按在两个键缝边上时，旁边那个键几乎不要代价。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "zh-rCN-w440dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TouchPointKeysTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @org.junit.Before fun resetTouch() { LiveTouch.clearForTest(); LiveMergedKeys.nine.clear(); LiveMergedKeys.fourteen.clear() }
    @After fun forget() { LiveTouch.clearForTest(); LiveMergedKeys.nine.clear(); LiveMergedKeys.fourteen.clear() }

    private val board get() = rule.onNodeWithTag("keyboard")
    private fun centerOf(text: String) = rule.onNodeWithText(text, ignoreCase = true, useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot.center - board.fetchSemanticsNode().boundsInRoot.topLeft

    private fun tap(at: Offset) { board.performTouchInput { down(at); advanceEventTime(30); up() }; rule.waitForIdle() }

    private var typingCorrection by mutableStateOf(false)

    private fun nine(neighborCorrection: Boolean) {
        AppFonts.initialize(rule.activity.application)
        val controller = mock<T9InputController> { on { leftPanelState } doReturn T9InputController.LeftPanelState.IDLE }
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}, inputAdmissionTicket = { 1L },
            preeditEdit = PreeditEditCallbacks(onPreeditKeyInput = { true }))
        rule.setContent {
            CompositionLocalProvider(LocalKeyboardInputPreferences provides
                KeyboardInputPreferences(neighborCorrection = neighborCorrection, t9TypingCorrection = typingCorrection)) {
                T9KeyboardLayout({}, callbacks, KeyboardUiState(currentSchemaId = "t9_pinyin"), controller, Color.DarkGray,
                    Color.White, Color.Gray, modifier = Modifier.width(380.dp).height(250.dp).testTag("keyboard"))
            }
        }
        rule.waitForIdle()
    }

    @Test fun nineKeyTapNearTheBorder() {
        nine(neighborCorrection = true)
        val two = centerOf("ABC"); val five = centerOf("JKL")
        // 正中：旁边的键都贵。
        tap(five)
        val middle = LiveTouch.entryFor('5', use = true, LiveMergedKeys.nine)
        assertNotNull(middle)
        assertTrue(middle!!, cheapest(middle).second > 25)
        // 用过就没了。
        assertNull(LiveTouch.entryFor('5', use = true, LiveMergedKeys.nine))
        // 5 的上沿：2 几乎不要代价。
        tap(Offset(five.x, (two.y + five.y) / 2 + 3f))
        val border = LiveTouch.entryFor('5', use = true, LiveMergedKeys.nine)!!
        assertEquals(border, '2', cheapest(border).first)
        assertTrue(border, cheapest(border).second <= 25)
    }

    /** 键盘开着时拨「九键打字时纠错」：键没有挪，位置照样要交给新的登记处。 */
    @Test fun nineKeysStayMeasuredWhenASettingChanges() {
        nine(neighborCorrection = true)
        typingCorrection = true
        rule.waitForIdle()
        tap(centerOf("JKL"))
        assertNotNull(LiveTouch.entryFor('5', use = true, LiveMergedKeys.nine))
    }

    @Test fun nineKeyWithoutNeighbourCorrectionGivesNothing() {
        nine(neighborCorrection = false)
        tap(centerOf("JKL"))
        assertNull(LiveTouch.entryFor('5', use = true, LiveMergedKeys.nine))
    }

    @Test fun fourteenKeyTapNearTheBorder() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        KeysConfigHelper.loadConfig(app); KeyboardThemes.initFromConfig(app); AppFonts.initialize(app)
        val viewModel = spy(KeyboardViewModel(app))
        val callbacks = KeyboardCallbacks(onKeyPress = { _, _ -> }, onCandidateSelect = {}, onAssociationSelect = {})
        doReturn(mock<T9InputController>()).whenever(viewModel).bindT9Controller(callbacks)
        rule.setContent {
            KeyboardView(viewModel, KeyboardUiState(currentSchemaId = "pinyin_14jian"), callbacks,
                modifier = Modifier.width(400.dp).height(280.dp).testTag("keyboard"), inputSessionManagedByHost = true)
        }
        rule.waitForIdle()
        val upper = centerOf("ER"); val lower = centerOf("DF")
        tap(lower)
        val middle = LiveTouch.entryFor('D', use = true, LiveMergedKeys.fourteen)
        assertNotNull(middle)
        assertEquals('D', middle!![0])
        tap(Offset((upper.x + lower.x) / 2, (upper.y + lower.y) / 2 + 3f))
        val border = LiveTouch.entryFor('D', use = true, LiveMergedKeys.fourteen)!!
        assertEquals(border, 'E', border[1])
        assertTrue(border, border.drop(2).takeWhile { it.isDigit() }.toInt() <= 25)
    }

    /** 九键一段里代价最小的键和代价（十分之一奈特）："5,212,634" → 2、12。 */
    private fun cheapest(entry: String) = entry.substring(2).split(',').first().let { it[0] to it.substring(1).toInt() }
}
