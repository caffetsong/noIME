package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 长按空格给了语音、开着「键盘面板滑动光标」：不长按直接横滑空格移光标（用户 11-22）；
 * 长按到点开了语音以后横着挪不移光标；移动光标关闭时不接横滑。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class)
class SpaceSwipeCursorTest {
    @get:Rule val rule = createComposeRule()

    // 每个用例从独立的一次触摸开始。Robolectric 复用进程，上一用例移光标的
    // 200ms 防误触窗口不能吞掉下一用例的第一下空格。
    @org.junit.Before @org.junit.After
    fun resetGuard() = SpaceAfterCursorGuard.resetForTest()

    private var moved = 0
    private var verticalMoves = mutableListOf<Int>()
    private var spaces = 0
    private var voiceStarts = 0

    private fun setKey(
        gesture: CursorGestureMode,
        spaceHold: SpaceHoldAction = SpaceHoldAction.VOICE_TOGGLE,
        onSwipeUp: (() -> Unit)? = null,
    ) {
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(spaceHold = spaceHold,
                    cursorGesture = gesture),
                LocalKeyboardInputActions provides KeyboardInputActions(
                    onCursorMove = { moved += it },
                    onCursorMoveVertical = { verticalMoves += it },
                    onVoiceToggle = { voiceStarts++ },
                    onVoiceHoldEnd = {}),
            ) {
                Box(Modifier.size(320.dp, 64.dp)) {
                    SpaceKeyButton(
                        onClick = { spaces++ },
                        backgroundColor = Color.White,
                        textColor = Color.Black,
                        onSwipeUp = onSwipeUp,
                        swipeUpLabel = if (onSwipeUp != null) "0" else null,
                        modifier = Modifier.testTag("space"),
                    )
                }
            }
        }
    }

    /** 从左边往右一小步一小步滑过大半个空格（每步 16 ms，远不到长按时长）。 */
    private fun swipeRight() {
        rule.onNodeWithTag("space").performTouchInput {
            down(Offset(10f, centerY))
            repeat(25) { moveBy(Offset(width * 0.03f, 0f)) }
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    @Test fun `quick horizontal swipe on space moves the cursor when keyboard swipe is on`() {
        setKey(CursorGestureMode.KEYBOARD)
        rule.mainClock.autoAdvance = false
        swipeRight()
        assertTrue("没移光标：$moved", moved > 0)
        assertEquals("横滑不该出空格", 0, spaces)
        assertEquals("横滑不该开语音", 0, voiceStarts)
    }

    /** 12-13：空格是功能键，不归各键盘「键上滑动」管；没有键盘选「移动光标」时横滑空格照样移光标。 */
    @Test fun `swipe on space moves the cursor even when no keyboard chose cursor`() {
        setKey(CursorGestureMode.NONE)
        rule.mainClock.autoAdvance = false
        swipeRight()
        assertTrue("没移光标：$moved", moved > 0)
        assertEquals(0, spaces)
        assertEquals(0, voiceStarts)
    }

    @Test fun singleMoveInsidePhoneSpaceKeyDoesNotWaitForAnotherMotionEvent() {
        setKey(CursorGestureMode.KEYBOARD)
        rule.onNodeWithTag("space").performTouchInput {
            down(center)
            moveBy(Offset(-38.dp.toPx(), 1.dp.toPx()), 50)
            up()
        }
        rule.runOnIdle {
            assertTrue(moved < 0)
            assertEquals(0, spaces)
            assertEquals(0, voiceStarts)
        }
    }

    @Test fun smallDriftStillTapsSpace() {
        setKey(CursorGestureMode.SPACE)
        rule.onNodeWithTag("space").performTouchInput {
            down(center)
            moveBy(Offset(18.dp.toPx(), 0f), 50)
            up()
        }
        rule.runOnIdle {
            assertEquals(0, moved)
            assertEquals(1, spaces)
        }
    }

    @Test fun sharedBottomGapCountsTheFirstMotionEvent() {
        rule.setContent {
            Box(Modifier.size(320.dp, 48.dp).bottomLiftCursor({ moved += it }) { emptyList() })
        }
        rule.onNodeWithTag("bottom-lift-cursor").performTouchInput {
            down(center)
            moveBy(Offset(-36.dp.toPx(), 0f), 50)
            up()
        }
        rule.runOnIdle { assertTrue(moved < 0) }
    }

    @Test fun `after the hold started voice, sliding sideways does not move the cursor`() {
        setKey(CursorGestureMode.KEYBOARD)
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("space").performTouchInput { down(Offset(10f, centerY)) }
        rule.mainClock.advanceTimeBy(600L)
        assertEquals(1, voiceStarts)
        rule.onNodeWithTag("space").performTouchInput {
            repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }
            repeat(8) { moveBy(Offset(0f, -15.dp.toPx())) }
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(0, moved)
        assertEquals(emptyList<Int>(), verticalMoves)
        assertFalse(spaces > 0)
    }

    @Test fun `quick horizontal swipe on space enters cursor mode and supports vertical line moves`() {
        setKey(CursorGestureMode.NONE, spaceHold = SpaceHoldAction.VOICE_TOGGLE)
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("space").performTouchInput {
            down(Offset(10f, centerY))
            // 不等长按计时，直接横滑超过点击容差进入光标模式。
            repeat(6) { moveBy(Offset(10.dp.toPx(), 0f)) }
            // 进入后再上滑、下滑，应触发垂直移动光标。
            repeat(8) { moveBy(Offset(0f, -15.dp.toPx())) }
            repeat(8) { moveBy(Offset(0f, 15.dp.toPx())) }
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("横滑应水平移动光标: $moved", moved > 0)
        assertTrue("进入光标模式后上滑应上移行: $verticalMoves", verticalMoves.any { it < 0 })
        assertTrue("进入光标模式后下滑应下移行: $verticalMoves", verticalMoves.any { it > 0 })
        assertEquals("不应输入空格", 0, spaces)
        assertEquals("不应触发语音", 0, voiceStarts)
    }

    @Test fun `swiping sideways then up moves cursor vertically without firing space swipe-up zero`() {
        var zeros = 0
        setKey(CursorGestureMode.NONE, spaceHold = SpaceHoldAction.VOICE_TOGGLE, onSwipeUp = { zeros++ })
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("space").performTouchInput {
            down(Offset(10f, centerY))
            repeat(6) { moveBy(Offset(10.dp.toPx(), 0f)) }
            repeat(8) { moveBy(Offset(0f, -15.dp.toPx())) }
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("横滑应水平移动光标: $moved", moved > 0)
        assertTrue("进光标后再上滑应上移行: $verticalMoves", verticalMoves.any { it < 0 })
        assertEquals("进光标后再上滑不应触发上滑输入 0", 0, zeros)
        assertEquals(0, spaces)
        assertEquals(0, voiceStarts)
    }

    @Test fun `swiping space up to type zero does not fire extra haptic feedback`() {
        var zeros = 0
        lateinit var hostView: android.view.View
        rule.setContent {
            hostView = androidx.compose.ui.platform.LocalView.current
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides KeyboardInputPreferences(spaceHold = SpaceHoldAction.VOICE_TOGGLE),
                LocalKeyboardInputActions provides KeyboardInputActions(),
            ) {
                Box(Modifier.size(240.dp, 64.dp)) {
                    SpaceKeyButton(
                        onClick = { spaces++ },
                        backgroundColor = Color.White,
                        textColor = Color.Black,
                        modifier = Modifier.testTag("space"),
                        onSwipeUp = { zeros++ },
                        swipeUpLabel = "0",
                        cornerLabel = "0",
                    )
                }
            }
        }
        val shadow = org.robolectric.Shadows.shadowOf(hostView)
        val before = shadow.lastHapticFeedbackPerformed()
        rule.onNodeWithTag("space").performTouchInput {
            down(center)
            moveBy(Offset(0f, -48.dp.toPx()), 40)
            up()
        }
        rule.waitForIdle()
        assertEquals(1, zeros)
        assertEquals(0, spaces)
        assertEquals("上滑输入 0 不应额外触发触感反馈", before, shadow.lastHapticFeedbackPerformed())
    }

    /** #933：键盘面板滑动光标起滑后垂直滑出当前字母行（甚至切过上/下排并回拉），仍持续移光标且不误出字或符号。 */
    @Test fun `keyboard panel cursor swipe keeps moving across vertical key rows without misfiring keys`() {
        AppFonts.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>())
        val prefs = KeyboardInputPreferences(cursorGesture = CursorGestureMode.KEYBOARD)
        val pressed = mutableListOf<String>()
        val stepsList = mutableListOf<Int>()
        val suppress = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(
                    onCursorMove = { stepsList += it },
                    onCommitText = { pressed += it },
                ),
                LocalSuppressCursorMove provides suppress,
            ) {
                Box(
                    Modifier.size(320.dp, 220.dp)
                        .testTag("panel")
                        .then(keyboardSwipeCursor({ stepsList += it }, prefs, suppress))
                ) {
                    SwipeableKeyButton(
                        text = "g",
                        onClick = { pressed += "g" },
                        onSwipe = { pressed += "up" },
                        onSwipeDown = { pressed += "down" },
                        backgroundColor = Color.White,
                        textColor = Color.Black,
                        modifier = Modifier.offset(y = 80.dp).size(60.dp).testTag("key-g"),
                        swipeText = "!",
                        swipeDownText = ".",
                    )
                }
            }
        }
        rule.onNodeWithTag("panel").performTouchInput {
            down(Offset(30.dp.toPx(), 110.dp.toPx()))
            // 先横向越过 60dp 激活键盘面板滑动光标。
            repeat(9) { moveBy(Offset(10.dp.toPx(), 0f)) }
        }
        rule.waitForIdle()
        val stepsAfterStart = stepsList.sum()
        assertTrue("横向滑过 60dp 后应已激活光标移动: $stepsList", stepsAfterStart > 0)

        // 接着大幅向上跨出原字母行并继续右滑（dy 远超 dx/4，仍在 220dp 面板内）。
        rule.onNodeWithTag("panel").performTouchInput {
            repeat(6) { moveBy(Offset(12.dp.toPx(), -14.dp.toPx())) }
        }
        rule.waitForIdle()
        val afterUpDrift = stepsList.sum()
        assertTrue("跨到上排后应继续向右移光标: start=$stepsAfterStart all=$stepsList", afterUpDrift > stepsAfterStart)

        // 再向下跨排并左滑回移，最后抬手。
        rule.onNodeWithTag("panel").performTouchInput {
            repeat(6) { moveBy(Offset(-15.dp.toPx(), 20.dp.toPx())) }
            up()
        }
        rule.waitForIdle()
        assertTrue("跨到下排并左滑后应向左回移光标: afterUp=$afterUpDrift all=$stepsList", stepsList.sum() < afterUpDrift)
        assertEquals("跨行滑光标不应触发任何字母或角标上屏", emptyList<String>(), pressed)
    }

    /** 开着「键盘面板滑动光标」（或当前键盘键上滑动含「移动光标」）且长按空格设为「移动光标」时，长按空格必须进光标模式而非连出空格。 */
    @Test fun `holding space moves cursor instead of repeating spaces when keyboard swipe cursor is also on`() {
        var cursorMode = false
        val prefs = CursorChoices.withSpaceHold(
            CursorChoices.withKeyboardSwipe(KeyboardInputPreferences(), true),
            SpaceHoldAction.CURSOR,
        ).forSlideKeyboard(SlideKeyboard.MERGED)
        assertEquals(CursorGestureMode.KEYBOARD, prefs.cursorGesture)
        assertEquals(SpaceHoldAction.CURSOR, prefs.effectiveSpaceHold)

        rule.setContent {
            CompositionLocalProvider(
                LocalKeyboardInputPreferences provides prefs,
                LocalKeyboardInputActions provides KeyboardInputActions(
                    onCursorMove = { moved += it },
                    onCursorModeChange = { cursorMode = it },
                ),
            ) {
                Box(Modifier.size(320.dp, 64.dp)) {
                    SpaceKeyButton(
                        onClick = { spaces++ },
                        backgroundColor = Color.White,
                        textColor = Color.Black,
                        modifier = Modifier.testTag("space"),
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("space").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(600L)
        assertTrue("长按空格应进入移动光标模式", cursorMode)
        assertEquals("长按空格不应变成连续空格", 0, spaces)

        rule.onNodeWithTag("space").performTouchInput {
            repeat(6) { moveBy(Offset(14.dp.toPx(), 0f)) }
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("按住拖动应移动光标: $moved", moved > 0)
        assertEquals("松手后仍不应输出连续空格", 0, spaces)
    }
}
