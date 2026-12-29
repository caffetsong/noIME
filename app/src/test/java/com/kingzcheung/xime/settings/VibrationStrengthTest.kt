package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** 12-07：四条振动参数滑条合成两条强度滑条，存的值和键盘读法不变。 */
class VibrationStrengthTest {
    @Test fun defaultLevelKeepsTheSystemVibration() {
        assertEquals(0 to 0, VibrationStrength.values(0, primitives = false, amplitudeControl = true))
        assertEquals(0, VibrationStrength.levelOf(0, 0, primitives = false))
    }

    @Test fun eachMotorGetsOnlyTheValueItUses() {
        // 线性马达：只认振幅。
        assertEquals(0 to 255, VibrationStrength.values(5, primitives = true, amplitudeControl = true))
        // 调不了振幅的老马达：只认时长。
        assertEquals(45 to 0, VibrationStrength.values(5, primitives = false, amplitudeControl = false))
        // 两个都能调：一起写。
        assertEquals(22 to 150, VibrationStrength.values(3, primitives = false, amplitudeControl = true))
    }

    @Test fun everyLevelReadsBackAsItself() {
        for (primitives in listOf(true, false)) for (amp in listOf(true, false)) for (level in VibrationStrength.LEVELS) {
            val (d, a) = VibrationStrength.values(level, primitives, amp)
            assertEquals("p=$primitives a=$amp", level, VibrationStrength.levelOf(d, a, primitives))
        }
    }

    @Test fun oldSliderValuesLandOnTheNearestLevel() {
        assertEquals(5, VibrationStrength.levelOf(100, 0, primitives = false))
        assertEquals(2, VibrationStrength.levelOf(15, 0, primitives = false))
        assertEquals(4, VibrationStrength.levelOf(0, 190, primitives = false))
        assertEquals(1, VibrationStrength.levelOf(5, 0, primitives = false))
    }

    /** #1035：备份里写进来的怪值读出来就钳住，送给系统振动接口的永远在合法范围。 */
    @Test fun storedValuesFromBackupsAreClamped() {
        assertEquals(0, VibrationStrength.safeDuration(-5))
        assertEquals(100, VibrationStrength.safeDuration(Int.MAX_VALUE))
        assertEquals(22, VibrationStrength.safeDuration(22))
        assertEquals(0, VibrationStrength.safeAmplitude(-1))
        assertEquals(255, VibrationStrength.safeAmplitude(256))
        for (v in listOf(Int.MIN_VALUE, -1, 0, 1, 255, 256, 1000, Int.MAX_VALUE)) {
            val a = VibrationStrength.safeAmplitude(v)
            val d = VibrationStrength.safeDuration(v)
            assert(a in 0..255 && d in 0..100)
        }
    }
}
