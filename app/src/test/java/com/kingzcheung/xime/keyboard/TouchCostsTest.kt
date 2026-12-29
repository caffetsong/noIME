package com.kingzcheung.xime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按键落点交给引擎的代价（TouchCosts / TouchTrail，12-21）。 */
class TouchCostsTest {
    // 键距 100、行距 120，键画 80×100（中间有空隙），每排错开半个键，和 LiveLetterKeysTest 同一块键盘。
    private val keys = buildMap {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { r, text ->
            text.forEachIndexed { c, ch -> put(ch, LetterKeyRect(c * 100f + r * 50f, r * 120f, 80f, 100f)) }
        }
    }
    private fun center(ch: Char) = keys.getValue(ch).let { it.x + it.width / 2 to it.y + it.height / 2 }
    private val near = encodeLetterNeighbors(keys).split(';').associate { it[0] to it.substring(2) }
    private fun entry(typed: Char, x: Float, y: Float) = TouchCosts.entry(typed, x, y, keys, 100f, 120f, near.getValue(typed))!!
    private fun costs(entry: String): Map<Char, Float> {
        val out = mutableMapOf<Char, Float>()
        var i = 1
        while (i < entry.length) {
            val letter = entry[i++]
            val start = i
            while (i < entry.length && entry[i].isDigit()) i++
            out[letter] = entry.substring(start, i).toInt() / 10f
        }
        return out
    }

    /** 按在 g 正中：邻键（这块键盘上是左右两个）都贵，但不超过 SLIP（认错键、端正按下去的也要纠得回来）；远的键不交。 */
    @Test fun centreTapMakesNeighboursDear() {
        val (x, y) = center('g')
        val entry = entry('g', x, y)
        assertEquals('g', entry[0])
        val c = costs(entry)
        assertEquals("fh".toSet(), near.getValue('g').toSet())
        for (letter in near.getValue('g')) assertEquals(TouchCosts.SLIP, c.getValue(letter), 0.11f)
        assertTrue(c.keys.none { it in "qpzm" })
        assertTrue(c.values.all { it < TouchCosts.CAP })
    }

    /** 按在 f、g 两键正中间（算 g）：f 几乎不要代价，h 很贵（超过上限就不交）。 */
    @Test fun borderTapMakesTheOtherKeyCheap() {
        val (fx, fy) = center('f')
        val (gx, _) = center('g')
        val c = costs(entry('g', (fx + gx) / 2 + 1f, fy))
        assertTrue(c.getValue('f') < 0.3f)
        assertEquals(TouchCosts.SLIP, c.getValue('h'), 0.11f)
        // 按代价从小到大排。
        val entry = entry('g', (fx + gx) / 2 + 1f, fy)
        assertEquals('f', entry[1])
    }

    /** 量不到时不交。 */
    @Test fun unmeasuredGivesNothing() {
        assertNull(TouchCosts.entry('g', 1f, 1f, emptyMap(), 100f, 120f, ""))
        assertNull(TouchCosts.entry('g', Float.NaN, 1f, keys, 100f, 120f, ""))
        assertNull(TouchCosts.entry('g', 1f, 1f, keys, 0f, 120f, ""))
    }

    /** 和引擎的编码一位对一位：删了字、中间改了的位置记成没有落点；全都没有时交空串（引擎照旧）。 */
    @Test fun trailFollowsTheInput() {
        val t = TouchTrail()
        assertEquals("sa12", t.next("", 's', "sa12"))
        assertEquals("sa12;hg3", t.next("s", 'h', "hg3"))
        // 删掉 h 再打 j。
        assertEquals("sa12;jh5", t.next("s", 'j', "jh5"))
        // 没有落点的键（实体键盘）占一位。
        assertEquals("sa12;jh5;?", t.next("sj", 'k', null))
        // 编码被改成别的（上屏后重打、光标挪了）：旧的都不算。
        assertEquals("", t.next("xy", 'z', null))
        assertEquals("?;?;?;ab2", t.next("xyz", 'a', "ab2"))
        // 落点和打出的字母不是同一个键时不交这一段。
        assertEquals("", TouchTrail().next("", 'a', "sa1"))
    }

    /** 量好的键盘直接给出落点，邻键表用交给引擎的那张；缺一个字母就不交。 */
    @Test fun liveKeyboardGivesTheSameEntry() {
        val (x, y) = center('g')
        try {
            LiveLetterKeys.publish(keys)
            assertEquals(entry('g', x + 30f, y), LiveLetterKeys.touchEntry('g', x + 30f, y))
            LiveLetterKeys.publish(keys - 'q')
            assertNull(LiveLetterKeys.touchEntry('g', x, y))
        } finally {
            LiveLetterKeys.publish(emptyMap())
        }
    }

    /** 行距按上下排中心之差。 */
    @Test fun rowPitchIsCentreDistance() {
        assertEquals(120f, LiveLetterKeys.rowPitch(keys.values), 0.001f)
        assertEquals(0f, LiveLetterKeys.rowPitch(emptyList()), 0.001f)
    }

    /** 14 键（12-22）：两个字母宽的键，横向的散布和 26 键一样（半个键距），键码一段一段照引擎的写法。 */
    @Test fun fourteenKeysGiveKeyCodes() {
        val board = buildMap {
            listOf("QETUO", "ADGJl", "ZCBm").forEachIndexed { r, text ->
                text.forEachIndexed { c, code -> put(code, LetterKeyRect(c * 200f + r * 100f, r * 120f, 190f, 110f)) }
            }
        }
        LiveMergedKeys.fourteen.publish(board)
        // D 正中：旁边的键都按「认错键」封顶，不会更便宜。
        val centre = LiveMergedKeys.fourteen.touchEntry('D', 200f + 100f + 95f, 120f + 55f)!!
        assertEquals('D', centre[0])
        assertTrue(costs(centre).values.all { it > TouchCosts.SLIP - 0.2f })
        // D 的上沿、偏左：上面的 E 几乎不要代价，隔着半个键宽的左右两个键仍然贵。
        val top = costs(LiveMergedKeys.fourteen.touchEntry('D', 200f + 95f + 30f, 118f)!!)
        assertTrue(top.getValue('E') < 1f)
        assertTrue(top.getValue('G') > 4f)
        assertNull(LiveMergedKeys.fourteen.touchEntry('Q', Float.NaN, 0f))
        // 缺一个键就不算数。
        LiveMergedKeys.fourteen.publish(board - 'm')
        assertNull(LiveMergedKeys.fourteen.touchEntry('D', 395f, 175f))
        LiveMergedKeys.fourteen.clear()
    }

    /** 九键的键码是数字，代价前要有逗号，引擎才分得开；关了邻键纠错（没有键位）时不交。 */
    @Test fun nineKeysSeparateCodeAndCost() {
        val board = ('2'..'9').associateWith { d ->
            val at = d - '1'
            LetterKeyRect(at % 3 * 200f, at / 3 * 120f, 190f, 110f)
        }
        assertNull(LiveMergedKeys.nine.touchEntry('5', 295f, 175f))
        NineKeyNeighbors(LiveMergedKeys.nine) { }.let { n -> for ((digit, rect) in board) n.place(digit, rect) }
        val entry = LiveMergedKeys.nine.touchEntry('5', 295f, 119f)!!
        assertTrue(entry, Regex("5(,[2-9]\\d{1,2})+").matches(entry))
        assertEquals('2', entry[2])
        assertTrue(entry.substring(3, entry.indexOf(',', 2)).toInt() < 10)
        LiveMergedKeys.nine.clear()
        assertNull(LiveMergedKeys.nine.touchEntry('5', 295f, 119f))
    }

    /** 九键选了前半句，剩下的数字从头算起：落点跟着去掉前面几个；分不清剩的是哪一段就都不要。 */
    @Test fun trailMovesWithWhatIsLeft() {
        val t = TouchTrail()
        "9684".forEachIndexed { i, d -> t.next("9684".take(i), d, "$d,${d - 1}5") }
        assertEquals("8,75;4,35", t.rebase("84"))
        assertEquals("8,75;4,35;6,55", t.next("84", '6', "6,55"))
        val twice = TouchTrail()
        "4242".forEachIndexed { i, d -> twice.next("4242".take(i), d, "$d,55") }
        assertEquals("", twice.rebase("42"))
        // 左边点了读音：前面变成字母加隔音符，位置错开了，后面打的才重新记。
        val rail = TouchTrail()
        "6444".forEachIndexed { i, d -> rail.next("6444".take(i), d, "$d,55") }
        assertEquals("?;?;?;?;?;4,55", rail.next("ni'44", '4', "4,55"))
    }

    @Test fun trailFollowsTheReadingsChosenOnTheRail() {
        fun typed(keys: String) = TouchTrail().also { t ->
            keys.forEachIndexed { i, d -> t.next(keys.take(i), d, "$d,${d - 1}$i") }
        }
        val t = typed("7464426")
        assertEquals("?;?;?;?;?;4,34;2,15;6,56", t.rail("7464426", "qing'426"))
        // 接着打，再点第二个字。
        assertEquals("?;?;?;?;?;4,34;2,15;6,56;7,69", t.next("qing'426", '7', "7,69"))
        assertEquals("?;".repeat(9) + "7,69", t.rail("qing'4267", "qing'gao'7"))
        // 一个一个撤回，落点还在。
        assertEquals("?;?;?;?;?;4,34;2,15;6,56;7,69", t.rail("qing'gao'7", "qing'4267"))
        assertEquals("7,60;4,31;6,52;4,33;4,34;2,15;6,56;7,69", t.rail("qing'4267", "74644267"))
        // 点过以后删了一个键再撤回。
        val shorter = typed("7464426")
        shorter.rail("7464426", "qing'426")
        assertEquals("7,60;4,31;6,52;4,33;4,34;2,15", shorter.rail("qing'42", "746442"))
        // 模糊音：选的读音比按的键长或短，后面的键照样对得上。
        assertEquals("?;?;?;?;?;2,13;6,54", typed("94626").rail("94626", "xing'26"))
        // 和记下的对不上：都不要。
        assertEquals("", typed("7464").rail("9999", "xx'99"))
        assertEquals("", typed("7464").rail("7464", "qing'88"))
        // 全点完了，没有剩下的键。
        assertEquals("", typed("7464").rail("7464", "qing"))
        assertEquals("", TouchTrail().rail("", ""))
    }

    /** 双拼也交落点（12-25）；五笔、注音这些不交。 */
    @Test fun whoSendsTouchPoints() {
        assertEquals(listOf("pinyin", "double_pinyin"), com.kingzcheung.xime.settings.InputScheme.entries.filter(LiveTouch::sentFor).map { it.id })
    }
}
