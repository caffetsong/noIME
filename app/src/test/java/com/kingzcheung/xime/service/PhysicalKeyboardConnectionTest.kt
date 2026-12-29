package com.kingzcheung.xime.service

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

class PhysicalKeyboardConnectionTest {
    private fun device(virtual: Boolean = false, enabled: Boolean = true,
                       type: Int = InputDevice.KEYBOARD_TYPE_ALPHABETIC, keyboardSource: Boolean = true,
                       descriptor: String = "kbd") = mock<InputDevice> {
        on { isVirtual } doReturn virtual
        on { isEnabled } doReturn enabled
        on { keyboardType } doReturn type
        on { supportsSource(InputDevice.SOURCE_KEYBOARD) } doReturn keyboardSource
        on { this.descriptor } doReturn descriptor
    }

    @Test fun `virtual keyboards and media buttons do not enable candidate numbers`() {
        assertFalse(hasPhysicalTextKeyboard(listOf(device(virtual = true),
            device(type = InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC),
            device(type = InputDevice.KEYBOARD_TYPE_NONE)), setOf("kbd")))
    }

    @Test fun `disabled and non keyboard devices do not count`() {
        assertFalse(hasPhysicalTextKeyboard(listOf(device(enabled = false), device(keyboardSource = false)), setOf("kbd")))
    }

    @Test fun `physical alphabetic keyboard connects and removal clears connection`() {
        val keyboard = device()
        assertTrue(hasPhysicalTextKeyboard(listOf(device(virtual = true), keyboard), setOf("kbd")))
        assertFalse(hasPhysicalTextKeyboard(listOf(device(virtual = true)), setOf("kbd")))
        assertFalse(hasPhysicalTextKeyboard(emptyList(), setOf("kbd")))
    }

    /** 车、遥控器、鼠标接收器也报「字母键盘」：没真打过字就不算（用户 11-25 电动车）。 */
    @Test fun `alphabetic device that never typed does not count`() {
        val car = device(descriptor = "car")
        assertFalse(hasPhysicalTextKeyboard(listOf(car), emptySet()))
        assertFalse(hasPhysicalTextKeyboard(listOf(car), setOf("kbd")))
        assertTrue(hasPhysicalTextKeyboard(listOf(car, device()), setOf("kbd")))
    }

    @Test fun `only letters digits and space prove a real keyboard`() {
        assertTrue(isTypingKey(KeyEvent.KEYCODE_A))
        assertTrue(isTypingKey(KeyEvent.KEYCODE_Z))
        assertTrue(isTypingKey(KeyEvent.KEYCODE_0))
        assertTrue(isTypingKey(KeyEvent.KEYCODE_SPACE))
        for (key in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_FORWARD, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_SHIFT_LEFT))
            assertFalse("keycode $key", isTypingKey(key))
    }

    /** 熄屏手势由触摸屏报成 F4（#1238 打语音电话弹出键盘）：触摸屏不是键盘，不开方案选单；键盘、投屏和手势工具照旧。 */
    @Test fun `screen off gestures reported as F4 do not open the scheme menu`() {
        fun f4(source: InputDevice?, id: Int = 5) = mock<KeyEvent> { on { deviceId } doReturn id; on { device } doReturn source }
        assertFalse(mayOpenSchemaMenu(f4(device(type = InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC))))
        assertTrue(mayOpenSchemaMenu(f4(device())))
        assertTrue(mayOpenSchemaMenu(f4(null)))
        assertTrue(mayOpenSchemaMenu(f4(device(virtual = true))))
        assertTrue(mayOpenSchemaMenu(f4(device(type = InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC), android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)))
    }
}
