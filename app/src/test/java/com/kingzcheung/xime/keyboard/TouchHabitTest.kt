package com.kingzcheung.xime.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random
import kotlin.random.asJavaRandom

/** 个人落点习惯（TouchHabit，12-22）。 */
class TouchHabitTest {
    private val keys = buildMap {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { r, text ->
            text.forEachIndexed { c, ch -> put(ch, LetterKeyRect(c * 100f + r * 50f, r * 120f, 80f, 100f)) }
        }
    }
    private fun center(k: LetterKeyRect) = k.x + k.width / 2 to k.y + k.height / 2
    private fun hit(x: Float, y: Float) = keys.minBy { (_, k) ->
        center(k).let { (cx, cy) -> maxOf(abs(x - cx) / 100f, abs(y - cy) / 120f) }
    }.key

    @After fun reset() { TouchHabit.clear(); LiveLetterKeys.publish(emptyMap()) }

    /** 按 [taps] 下随机的字母，手指平均偏 ([bx], [by]) 个键，散布同 TouchCosts；打出的是真正碰到的键。 */
    private fun type(taps: Int, bx: Float, by: Float, seed: Int = 1) {
        val rng = Random(seed)
        val gauss = rng.asJavaRandom()
        repeat(taps) {
            val (cx, cy) = center(keys.values.random(rng))
            val x = cx + (bx + TouchCosts.SIGMA * gauss.nextGaussian().toFloat()) * 100f
            val y = cy + (by + TouchCosts.SIGMA * gauss.nextGaussian().toFloat()) * 120f
            TouchHabit.offset(hit(x, y), x, y, keys, 100f, 120f, use = true)
        }
        TouchHabit.settle()
    }
    private fun known(letter: Char): TouchHabit.Offset {
        val (x, y) = center(keys.getValue(letter))
        return TouchHabit.offset(letter, x, y, keys, 100f, 120f, use = false)
    }

    /** 偏右下的手指：两边都学到，接近真正的偏移、不过头。 */
    @Test fun learnsTheUsualOffset() {
        TouchHabit.learning = true
        type(4000, 0.18f, 0.15f)
        for (letter in "sk") {
            val o = known(letter)
            assertTrue("$letter $o", o.x in 0.11f..0.21f && o.y in 0.07f..0.18f)
        }
    }

    /** 不偏的手指学不出偏移；才按几下不下结论。 */
    @Test fun staysAtZeroWithoutAHabit() {
        TouchHabit.learning = true
        type(4000, 0f, 0f)
        for (letter in "sk") assertTrue(known(letter).let { abs(it.x) < 0.04f && abs(it.y) < 0.04f })
        TouchHabit.clear()
        TouchHabit.learning = true
        type(20, 0.18f, 0.15f)
        assertTrue(known('k').let { abs(it.x) < 0.05f && abs(it.y) < 0.05f })
    }

    /** 不许学的时候（无痕、锁定词序）不记；只看不用的那一次也不记。 */
    @Test fun recordsOnlyWhenAllowed() {
        type(500, 0.18f, 0.15f)
        assertEquals("", TouchHabit.encode())
        TouchHabit.learning = true
        known('s')
        assertEquals("", TouchHabit.encode())
    }

    /** 新记的到键盘收起才用：同一个字母按下、抬手两次算出的要一样。 */
    @Test fun changesOnlyWhenSettled() {
        TouchHabit.learning = true
        type(3000, 0.18f, 0.15f)
        val before = known('s')
        repeat(200) { TouchHabit.offset('s', center(keys.getValue('s')).first - 30f, 60f, keys, 100f, 120f, use = true) }
        assertEquals(before, known('s'))
        TouchHabit.settle()
        assertNotEquals(before, known('s'))
    }

    /** 存了再读一样；坏的行跳过；换了大小的键盘另算。 */
    @Test fun survivesSaving() {
        TouchHabit.learning = true
        type(3000, 0.18f, 0.15f)
        val before = known('k')
        val text = TouchHabit.encode()
        assertTrue(text.lines().all { Regex("[1-3],-?\\d+,-?\\d+,[lr]( -?\\d+\\.\\d+){5}").matches(it) })
        TouchHabit.clear()
        TouchHabit.decode("bad line\n1,1,1,l x 1 1 1 1\n1,1,1,l 1 1 1 1 NaN\n1,1,1,l 9 9 9 9 1\n$text")
        assertEquals(before.x, known('k').x, 0.001f)
        assertEquals(before.y, known('k').y, 0.001f)
        assertEquals(text, TouchHabit.encode())
        val (x, y) = center(keys.getValue('k'))
        assertEquals(TouchHabit.Offset(0f, 0f), TouchHabit.offset('k', x, y, keys, 200f, 120f, use = false))
    }

    /** 交给引擎的代价按减掉习惯以后的落点算：一直偏右的人按在 s 的右边，不再像快按到 d。 */
    @Test fun costsUseTheCorrectedPoint() {
        LiveLetterKeys.publish(keys)
        val (cx, cy) = center(keys.getValue('s'))
        val plain = LiveLetterKeys.touchEntry('s', cx + 32f, cy)!!
        TouchHabit.learning = true
        type(4000, 0.18f, 0f)
        val learned = LiveLetterKeys.touchEntry('s', cx + 32f, cy)!!
        fun d(entry: String) = Regex("d(\\d+)").find(entry)!!.groupValues[1].toInt()
        assertTrue("$plain $learned", d(learned) > d(plain) + 5)
    }
}
