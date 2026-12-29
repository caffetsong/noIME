package com.kingzcheung.xime.service

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GitHub #757：全键盘手机按键盘布局打出的符号，要换成普通键盘上的那个键，走中文标点。 */
class HardwareLayoutSymbolTest {
    @Test fun altSymbolLayerMapsToTheOrdinarySymbolKey() {
        // Titan 2 类键盘：Alt+字母打出 . , ? ! 等。
        assertEquals(KeyEvent.KEYCODE_PERIOD to false, hardwareLayoutSymbol(KeyEvent.KEYCODE_M, alt = true, layoutChar = '.'))
        assertEquals(KeyEvent.KEYCODE_COMMA to false, hardwareLayoutSymbol(KeyEvent.KEYCODE_N, alt = true, layoutChar = ','))
        assertEquals(KeyEvent.KEYCODE_SLASH to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_B, alt = true, layoutChar = '?'))
        assertEquals(KeyEvent.KEYCODE_1 to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_Q, alt = true, layoutChar = '!'))
        assertEquals(KeyEvent.KEYCODE_9 to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_O, alt = true, layoutChar = '('))
        assertEquals(KeyEvent.KEYCODE_APOSTROPHE to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_L, alt = true, layoutChar = '"'))
        assertEquals(KeyEvent.KEYCODE_SEMICOLON to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_K, alt = true, layoutChar = ':'))
    }

    @Test fun standaloneSymbolKeysWithoutKeycodeMappingAreRouted() {
        assertEquals(KeyEvent.KEYCODE_2 to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_AT, alt = false, layoutChar = '@'))
        assertEquals(KeyEvent.KEYCODE_3 to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_POUND, alt = false, layoutChar = '#'))
        assertEquals(KeyEvent.KEYCODE_8 to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_STAR, alt = false, layoutChar = '*'))
        assertEquals(KeyEvent.KEYCODE_EQUALS to true, hardwareLayoutSymbol(KeyEvent.KEYCODE_PLUS, alt = false, layoutChar = '+'))
    }

    @Test fun everyRoutedKeyTypesTheSameSymbol() {
        for (c in "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~") {
            val (code, shift) = hardwareLayoutSymbol(KeyEvent.KEYCODE_A, alt = true, layoutChar = c) ?: error("no key for $c")
            assertEquals(c.toString(), keyCodeToKey(code, shift))
        }
    }

    @Test fun ordinaryKeysLettersDigitsAndNothingKeepTheirPath() {
        // 普通键盘的符号键、小键盘照旧按键码。
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_PERIOD, alt = false, layoutChar = '.'))
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_2, alt = false, layoutChar = '@'))
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_NUMPAD_ADD, alt = false, layoutChar = '+'))
        // Alt 数字层、字母、没有字（普通电脑键盘 Alt+字母）不归这里。
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_W, alt = true, layoutChar = '1'))
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_A, alt = false, layoutChar = 'a'))
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_A, alt = true, layoutChar = null))
        // 不认得的符号（€ 等）照旧交给应用。
        assertNull(hardwareLayoutSymbol(KeyEvent.KEYCODE_E, alt = true, layoutChar = '€'))
    }
}
