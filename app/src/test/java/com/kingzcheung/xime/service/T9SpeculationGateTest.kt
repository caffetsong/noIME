package com.kingzcheung.xime.service

import com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 九键按下先算的键盘门槛要认九键真实的键盘状态 [KeyboardLayoutState.T9Pinyin]（九键拼音方案下键盘就是这个状态，
 * 见 initialKeyboardLayoutState / transition）。12-14：原来判 Chinese，九键从 12-08 起一次没先算过。
 */
class T9SpeculationGateTest {
    @Test fun nineKeyPinyinKeyboardSpeculatesDigits() {
        assertTrue(t9DigitSpeculationKeyboard(KeyboardLayoutState.T9Pinyin))
    }

    @Test fun otherKeyboardsDoNot() {
        for (state in listOf(KeyboardLayoutState.Chinese, KeyboardLayoutState.English, KeyboardLayoutState.Number,
            KeyboardLayoutState.Symbol, KeyboardLayoutState.CommonSymbol, KeyboardLayoutState.Stroke)) {
            assertFalse("$state", t9DigitSpeculationKeyboard(state))
        }
    }
}
