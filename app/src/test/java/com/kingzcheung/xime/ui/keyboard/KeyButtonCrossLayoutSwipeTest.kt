package com.kingzcheung.xime.ui.keyboard

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-xhdpi")
class KeyButtonCrossLayoutSwipeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun testSwipe(
        preferences: KeyboardInputPreferences,
        letterGlideOwnsDrag: Boolean,
        englishLetters: Boolean = false,
    ): List<String> {
        AppFonts.initialize(rule.activity.application)
        val emitted = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides preferences,
                LocalKeyboardInputActions provides KeyboardInputActions(englishLetters = englishLetters),
                LocalLetterGlide provides letterGlideOwnsDrag,
                LocalT9GlideKeys provides null,
            ) {
                SwipeableKeyButton(
                    text = "q",
                    letterGroup = "q",
                    onClick = { emitted += "tap:q" },
                    backgroundColor = Color.Black,
                    textColor = Color.White,
                    modifier = Modifier.size(64.dp, 64.dp).testTag("key-q"),
                    swipeText = "1",
                    swipeDownText = "~",
                    symbolInputText = "1",
                    symbolInputDownText = "~",
                    onSwipe = { emitted += "up:$it" },
                    onSwipeDown = { emitted += "down:$it" },
                )
            }
        }
        rule.onNodeWithTag("key-q", useUnmergedTree = true).performTouchInput {
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, 8.dp.toPx() * step), delayMillis = 20)
            up()
            advanceEventTime(30)
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, -8.dp.toPx() * step), delayMillis = 20)
            up()
        }
        rule.waitForIdle()
        return emitted
    }

    @Test fun englishGlideEnabledDoesNotDisableChineseOrMergedCornerSwipes() {
        val prefs = KeySlideMode.toggle(
            KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE),
            KeySlideMode.GLIDE,
            enabled = true,
        ).copy(glideTyping = true, chineseGlideTyping = false, t9GlideTyping = false)
        val emitted = testSwipe(prefs, letterGlideOwnsDrag = false, englishLetters = false)
        assertEquals(listOf("up:1", "down:~"), emitted)
    }

    @Test fun t9GlideEnabledDoesNotDisableQwertyCornerSwipes() {
        val prefs = KeySlideMode.toggle(
            KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE),
            KeySlideMode.GLIDE,
            enabled = true,
        ).copy(glideTyping = false, chineseGlideTyping = false, t9GlideTyping = true)
        val emitted = testSwipe(prefs, letterGlideOwnsDrag = false, englishLetters = true)
        assertEquals(listOf("up:1", "down:~"), emitted)
    }

    @Test fun activeChineseGlideYieldsCornerSwipesAndUsesLongPressMenu() {
        AppFonts.initialize(rule.activity.application)
        val prefs = KeySlideMode.toggle(
            KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE),
            KeySlideMode.GLIDE,
            enabled = true,
        ).copy(glideTyping = false, chineseGlideTyping = true, t9GlideTyping = false)
        val emitted = mutableListOf<String>()
        val shownState = mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(englishLetters = false),
                LocalLetterGlide provides true,
                LocalT9GlideKeys provides null,
            ) {
                SwipeableKeyButton(
                    text = "q",
                    letterGroup = "q",
                    onClick = { emitted += "tap:q" },
                    backgroundColor = Color.Black,
                    textColor = Color.White,
                    modifier = Modifier.size(64.dp, 64.dp).testTag("key-q"),
                    swipeText = "1",
                    swipeDownText = "~",
                    symbolInputText = "1",
                    symbolInputDownText = "~",
                    onSwipe = { emitted += "up:$it" },
                    onSwipeDown = { emitted += "down:$it" },
                    onSwipeStateChange = { state, _ -> if (state.isLongPress) shownState.value = true },
                )
            }
        }
        rule.onNodeWithTag("key-q", useUnmergedTree = true).performTouchInput {
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, 8.dp.toPx() * step), delayMillis = 20)
            up()
        }
        rule.waitForIdle()
        assertTrue("Active glide should suppress corner vertical swipe: $emitted", emitted.isEmpty())

        rule.onNodeWithTag("key-q", useUnmergedTree = true).performTouchInput {
            down(center)
            advanceEventTime(prefs.symbolLongPressMs + 100L)
            up()
        }
        rule.waitForIdle()
        assertTrue(shownState.value)
        assertEquals(listOf("up:1"), emitted)
    }

    @Test fun activeGlideExposesLowerCornerSymbolViaTwoCellLongPressMenu() {
        AppFonts.initialize(rule.activity.application)
        val prefs = KeySlideMode.toggle(
            KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE),
            KeySlideMode.GLIDE,
            enabled = true,
        ).copy(glideTyping = true, chineseGlideTyping = false, t9GlideTyping = true)
        val emitted = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(englishLetters = true),
                LocalLetterGlide provides true,
                LocalT9GlideKeys provides null,
            ) {
                SwipeableKeyButton(
                    text = "t",
                    letterGroup = "t",
                    onClick = { emitted += "tap:t" },
                    backgroundColor = Color.Black,
                    textColor = Color.White,
                    modifier = Modifier.size(64.dp, 64.dp).testTag("key-t"),
                    swipeText = "5",
                    swipeDownText = "%",
                    symbolInputText = "5",
                    symbolInputDownText = "%",
                    onSwipe = { emitted += "up:$it" },
                    onSwipeDown = { emitted += "down:$it" },
                )
            }
        }
        // Long-press on 't', then slide right by one cell to select the lower corner '%'
        rule.onNodeWithTag("key-t", useUnmergedTree = true).performTouchInput {
            down(center)
            advanceEventTime(prefs.symbolLongPressMs + 100L)
            moveTo(center + Offset(48.dp.toPx(), 0f), delayMillis = 20)
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf("down:%"), emitted)
    }

    @Test fun inactiveLiveStrokeAssistInEnglishOrIdleKeepsCornerSwipesWorking() {
        AppFonts.initialize(rule.activity.application)
        val prefs = KeySlideMode.toggle(
            KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE),
            KeySlideMode.STROKE_ASSIST,
            enabled = true,
        )
        val emitted = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(englishLetters = false),
                LocalLetterGlide provides false,
                LocalStrokeAssistSlideActive provides false,
            ) {
                SwipeableKeyButton(
                    text = "ty",
                    letterGroup = "ty",
                    onClick = { emitted += "tap:ty" },
                    backgroundColor = Color.Black,
                    textColor = Color.White,
                    modifier = Modifier.size(64.dp, 64.dp).testTag("key-ty"),
                    swipeText = "5",
                    swipeDownText = "%",
                    symbolInputText = "5",
                    symbolInputDownText = "%",
                    onSwipe = { emitted += "up:$it" },
                    onSwipeDown = { emitted += "down:$it" },
                )
            }
        }
        rule.onNodeWithTag("key-ty", useUnmergedTree = true).performTouchInput {
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, 8.dp.toPx() * step), delayMillis = 20)
            up()
            advanceEventTime(30)
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, -8.dp.toPx() * step), delayMillis = 20)
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf("up:5", "down:%"), emitted)
    }

    @Test fun fourteenKeyPairCoexistsFourDirectionsWithCornerSymbolsAndAllOtherLayoutSlidesEnabled() {
        AppFonts.initialize(rule.activity.application)
        // 同时开启：角标符号（上下滑 50dp）+ 14 键左右滑选字母（24dp）+ 英文 26 键滑行 + 九键滑行 + 笔画辅助 + 中文 26 键键盘手写
        var prefs = KeyboardInputPreferences(cursorGesture = CursorGestureMode.SPACE)
        prefs = KeySlideMode.toggle(prefs, KeySlideMode.CORNER_SYMBOL, enabled = true)
        prefs = KeySlideMode.toggle(prefs, KeySlideMode.GLIDE, enabled = true)
            .copy(glideTyping = true, chineseGlideTyping = false, t9GlideTyping = true)
        prefs = KeySlideMode.toggle(prefs, KeySlideMode.STROKE_ASSIST, enabled = true)
        prefs = KeySlideMode.toggle(prefs, KeySlideMode.HANDWRITING, enabled = true)
        assertTrue(prefs.cornerSwipeActive)
        assertTrue(prefs.fourteenLetterSwipeActive)

        val emitted = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(englishLetters = false),
                LocalFourteenKeyLayout provides true,
                LocalLetterGlide provides false,
                LocalT9GlideKeys provides null,
                LocalStrokeAssistSlideActive provides false,
            ) {
                SwipeableKeyButton(
                    text = "QW",
                    letterGroup = "qw",
                    onClick = { emitted += "tap:QW" },
                    onLetterSelection = { emitted += "letter:$it" },
                    backgroundColor = Color.Black,
                    textColor = Color.White,
                    modifier = Modifier.size(72.dp, 64.dp).testTag("key-qw"),
                    swipeText = "1",
                    swipeDownText = "+",
                    symbolInputText = "1",
                    symbolInputDownText = "+",
                    onSwipe = { emitted += "up:$it" },
                    onSwipeDown = { emitted += "down:$it" },
                )
            }
        }
        // 1. 左滑 30dp（> 24dp 字母触发距离、< 50dp 角标距离）→ 选左字母 q
        // 2. 右滑 30dp → 选右字母 w
        // 3. 下滑 64dp（默认下拖拉出上角标数字 1）→ 出 1
        // 4. 上滑 64dp（默认上推拉出下角标标点 +）→ 出 +
        // 5. 点按 → 出代表键 QW
        rule.onNodeWithTag("key-qw", useUnmergedTree = true).performTouchInput {
            down(center)
            for (step in 1..6) moveTo(center + Offset(-5.dp.toPx() * step, 0f), delayMillis = 15)
            up()
            advanceEventTime(30)
            down(center)
            for (step in 1..6) moveTo(center + Offset(5.dp.toPx() * step, 0f), delayMillis = 15)
            up()
            advanceEventTime(30)
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, 8.dp.toPx() * step), delayMillis = 15)
            up()
            advanceEventTime(30)
            down(center)
            for (step in 1..8) moveTo(center + Offset(0f, -8.dp.toPx() * step), delayMillis = 15)
            up()
            advanceEventTime(30)
            down(center)
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf("letter:q", "letter:w", "up:1", "down:+", "tap:QW"), emitted)
    }
}
