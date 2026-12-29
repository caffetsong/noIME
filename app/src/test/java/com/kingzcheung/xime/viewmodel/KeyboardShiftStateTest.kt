package com.kingzcheung.xime.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardShiftStateTest {
    @Test
    fun `single shift affects one character then returns to lowercase`() {
        val shift = KeyboardShiftState()
        assertFalse(shift.mode.value.isShifted)
        shift.singleTap()
        assertEquals(ShiftMode.SINGLE, shift.mode.value)
        assertTrue(shift.mode.value.isShifted)
        shift.onCharacterTyped()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertFalse(shift.mode.value.isShifted)
    }

    @Test
    fun `double tap locks uppercase through multiple characters`() {
        val shift = KeyboardShiftState()
        // The button first dispatches a single tap, then upgrades the second tap to caps lock.
        shift.singleTap()
        shift.doubleTap()
        repeat(3) { shift.onCharacterTyped() }
        assertEquals(ShiftMode.CAPS, shift.mode.value)
        assertTrue(shift.mode.value.isShifted)
        shift.singleTap()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertFalse(shift.mode.value.isShifted)
    }

    @Test
    fun `two single toggles cancel without typing`() {
        val shift = KeyboardShiftState()
        shift.singleTap()
        shift.singleTap()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertFalse(shift.mode.value.isShifted)
    }

    @Test
    fun `setting shifted enters single shift and can be turned off by the shift key`() {
        val shift = KeyboardShiftState()
        shift.setShifted(true)
        assertEquals(ShiftMode.SINGLE, shift.mode.value)
        assertTrue(shift.mode.value.isShifted)
        shift.singleTap()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertFalse(shift.mode.value.isShifted)
    }

    @Test
    fun `setting shifted does not replace caps lock with a single character`() {
        val shift = KeyboardShiftState()
        shift.doubleTap()
        shift.setShifted(true)
        shift.onCharacterTyped()
        assertEquals(ShiftMode.CAPS, shift.mode.value)
        shift.setShifted(false)
        assertEquals(ShiftMode.OFF, shift.mode.value)
    }

    @Test
    fun `new session reset clears single shift and caps lock`() {
        val shift = KeyboardShiftState()
        shift.singleTap()
        shift.reset()
        assertFalse(shift.mode.value.isShifted)
        shift.doubleTap()
        shift.reset()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertFalse(shift.mode.value.isShifted)
    }

    @Test
    fun `rapid typing uses current shift even before the key label recomposes`() {
        val shift = KeyboardShiftState()
        shift.singleTap()
        assertEquals("Q", shift.mode.value.applyToKey("q"))
        shift.onCharacterTyped()
        assertEquals("q", shift.mode.value.applyToKey("Q"))
    }

    @Test
    fun `caps lock preserves editor actions symbols and custom text`() {
        for (key in listOf("delete", "space", "enter", "mode_change", "，", "拼音a")) {
            assertEquals(key, ShiftMode.CAPS.applyToKey(key))
        }
    }
    @Test fun `holding shift persists across letters and release restores lowercase`() {
        val shift = KeyboardShiftState()
        shift.beginHold()
        repeat(3) {
            assertEquals("A", shift.mode.value.applyToKey("a"))
            shift.onCharacterTyped()
        }
        assertTrue(shift.endHold())
        assertEquals(ShiftMode.OFF, shift.mode.value)
    }
    @Test fun `unused hold can cancel or become a single tap and caps survives temporary hold`() {
        val shift = KeyboardShiftState()
        shift.beginHold(); assertFalse(shift.endHold())
        assertEquals(ShiftMode.OFF, shift.mode.value)
        shift.singleTap(); shift.beginHold(); shift.onCharacterTyped(); shift.endHold()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        shift.doubleTap(); shift.beginHold(); shift.onCharacterTyped(); shift.endHold()
        assertEquals(ShiftMode.CAPS, shift.mode.value)
        shift.reset(); shift.endHold(); assertEquals(ShiftMode.OFF, shift.mode.value)
    }

    /** 引擎部署完等重置键盘的时刻手指还按着 Shift：后面的字母仍大写，松手回小写（含之前的锁定）。 */
    @Test fun `keyboard reset while shift is held keeps it held until release`() {
        for (before in listOf(ShiftMode.OFF, ShiftMode.SINGLE, ShiftMode.CAPS)) {
            val shift = KeyboardShiftState()
            if (before == ShiftMode.SINGLE) shift.singleTap()
            if (before == ShiftMode.CAPS) shift.doubleTap()
            shift.beginHold()
            shift.onCharacterTyped()
            shift.reset()
            assertEquals(ShiftMode.HELD, shift.mode.value)
            assertEquals("M", shift.mode.value.applyToKey("m"))
            shift.setShifted(false)
            assertEquals(ShiftMode.HELD, shift.mode.value)
            assertTrue(shift.endHold())
            assertEquals("重置清掉了 $before", ShiftMode.OFF, shift.mode.value)
        }
    }

    @Test fun `autoCaps shows visual single shift without mutating manual shift mode`() {
        val shift = KeyboardShiftState()
        shift.setAutoCaps(true)
        assertTrue(shift.autoCaps.value)
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertEquals(ShiftMode.SINGLE, visualShiftMode(shift.mode.value, shift.autoCaps.value))

        // 句首亮着自动大写时点一下 Shift：取消本次自动大写并抑制，再同步也不会弹回大写。
        shift.singleTap()
        assertFalse(shift.autoCaps.value)
        assertTrue(shift.isAutoCapsSuppressed)
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertEquals(ShiftMode.OFF, visualShiftMode(shift.mode.value, shift.autoCaps.value))
        shift.setAutoCaps(true)
        assertFalse(shift.autoCaps.value)

        // 再点一下 Shift 进入手动单次大写；双击进大写锁定。
        shift.singleTap()
        assertFalse(shift.isAutoCapsSuppressed)
        assertEquals(ShiftMode.SINGLE, shift.mode.value)
        assertEquals(ShiftMode.SINGLE, visualShiftMode(shift.mode.value, shift.autoCaps.value))
        shift.doubleTap()
        assertEquals(ShiftMode.CAPS, shift.mode.value)
        assertEquals(ShiftMode.CAPS, visualShiftMode(shift.mode.value, shift.autoCaps.value))
    }

    @Test fun `double tap from autoCaps upgrades to caps lock and typing clears autoCaps`() {
        val shift = KeyboardShiftState()
        shift.setAutoCaps(true)
        // Shift 按钮双击时会先触发一次 singleTap 再触发 doubleTap。
        shift.singleTap()
        shift.doubleTap()
        assertEquals(ShiftMode.CAPS, shift.mode.value)
        assertFalse(shift.autoCaps.value)
        assertFalse(shift.isAutoCapsSuppressed)

        // 取消锁定再恢复句首自动大写，打一个字后立刻熄灭并清抑制。
        shift.singleTap()
        assertEquals(ShiftMode.OFF, shift.mode.value)
        assertTrue(shift.isAutoCapsSuppressed)
        shift.clearAutoCapsSuppression()
        shift.setAutoCaps(true)
        assertTrue(shift.autoCaps.value)
        shift.onCharacterTyped()
        assertFalse(shift.autoCaps.value)
        assertFalse(shift.isAutoCapsSuppressed)
    }

}
