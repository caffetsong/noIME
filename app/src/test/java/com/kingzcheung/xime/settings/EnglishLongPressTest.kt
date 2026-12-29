package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 英文长按按分类选（他 12-14「英文长按给一个设置页面出什么符号，上下角标符号、数字、各种西欧键盘字母，分类选择」）。
 * 目的：出什么由用户勾；不动设置的人和以前一模一样（默认 = xime.yaml qwerty_en 那张表，他 12-01 定的）。
 */
class EnglishLongPressTest {
    private fun repoFile(rel: String): File {
        for (base in listOf(File("."), File("app"), File(".."))) {
            val f = File(base, rel)
            if (f.exists()) return f
        }
        error("file not found: $rel")
    }

    /** xime.yaml 英文 qwerty_en 每个字母键的长按列表。 */
    private val builtIn: Map<String, List<String>> by lazy {
        val text = repoFile("src/main/assets/xime.yaml").readText()
        val section = text.substringAfter("\n  qwerty_en:\n").substringBefore("\n  qwerty_")
        ('a'..'z').associate { c ->
            val key = c.toString()
            val line = section.lines().first { it.trimStart().startsWith("$key: { tap: \"$key\"") }
            val values = line.substringAfter("long_press:").substringAfter("values: [").substringBefore("]")
            key to Regex("\"([^\"]*)\"").findAll(values).map { it.groupValues[1] }.toList()
        }
    }

    private fun config(items: List<String>) = LongPressConfig("bubble", items.map { GestureDef(label = it, value = it) })

    private fun press(key: String, vararg groups: EnglishLongPressGroup, position: (Char) -> Char = { it }): List<String> =
        EnglishLongPress.apply(config(builtIn.getValue(key)), key, groups.toSet(), position)!!.values.map { it.label }

    @Test fun defaultLeavesTheBuiltInTableUntouched() {
        assertEquals(setOf(EnglishLongPressGroup.WESTERN), EnglishLongPress.DEFAULT)
        for ((key, items) in builtIn) {
            val original = config(items)
            assertSame(key, original, EnglishLongPress.apply(original, key, EnglishLongPress.DEFAULT))
        }
    }

    /** 西欧字母这一类和 xime.yaml 的表逐字一样：表里除了大小写全归这一类，算法走一遍结果也不变。 */
    @Test fun westernGroupIsExactlyTheBuiltInAccents() {
        for ((key, items) in builtIn) {
            assertEquals(key, listOf(key, key.uppercase()) + EnglishLongPress.WESTERN[key[0]].orEmpty(), items)
            // 不走捷径（多勾一个数字类）时，去掉那个数字也一样。
            val digit = EnglishLongPress.digitAt(key[0])?.toString()
            assertEquals(key, items, press(key, EnglishLongPressGroup.WESTERN, EnglishLongPressGroup.DIGITS).filter { it != digit })
        }
    }

    @Test fun pinyinTonesOnEnglish() {
        // GitHub 983：英文键盘长按出 ā á ǎ à。
        assertEquals(listOf("a", "A", "ā", "á", "ǎ", "à"), press("a", EnglishLongPressGroup.PINYIN_TONES))
        assertEquals(listOf("v", "V", "ü", "ǖ", "ǘ", "ǚ", "ǜ"), press("v", EnglishLongPressGroup.PINYIN_TONES))
        // 和西欧字母一起勾：声调顺序不乱，西欧接在后面，重复的不再出。
        assertEquals(listOf("a", "A", "ā", "á", "ǎ", "à", "â", "ã", "ä", "å", "æ"),
            press("a", EnglishLongPressGroup.PINYIN_TONES, EnglishLongPressGroup.WESTERN))
    }

    @Test fun nothingTickedLeavesOnlyCase() {
        for (key in builtIn.keys) assertEquals(key, listOf(key, key.uppercase()), press(key))
    }

    @Test fun digitsFollowTheFirstRowCell() {
        assertEquals(listOf("q", "Q", "1"), press("q", EnglishLongPressGroup.DIGITS))
        assertEquals(listOf("p", "P", "0"), press("p", EnglishLongPressGroup.DIGITS))
        assertEquals(listOf("a", "A"), press("a", EnglishLongPressGroup.DIGITS))
        // AZERTY：a 在 q 那一格，长按 a 出 1（和角标同一格）。
        assertEquals(listOf("a", "A", "1"), press("a", EnglishLongPressGroup.DIGITS) { if (it == 'a') 'q' else it })
    }

    @Test fun superscriptBeforeSubscript() {
        assertEquals(listOf("w", "W", "²", "₂"), press("w", EnglishLongPressGroup.DIGIT_SCRIPTS))
        assertEquals(listOf("x", "X", "ˣ", "ₓ"), press("x", EnglishLongPressGroup.LETTER_SCRIPTS))
        assertEquals(listOf("q", "Q"), press("q", EnglishLongPressGroup.LETTER_SCRIPTS))
        assertEquals(listOf("o", "O", "9", "ò", "ó", "ô", "õ", "ö", "ø", "⁹", "₉", "ᵒ", "ₒ"),
            press("o", EnglishLongPressGroup.DIGITS, EnglishLongPressGroup.WESTERN, EnglishLongPressGroup.DIGIT_SCRIPTS,
                EnglishLongPressGroup.LETTER_SCRIPTS))
    }

    @Test fun mergedKeysCountEveryLetter() {
        val merged = EnglishLongPress.apply(config(listOf("Q", "W", "q", "w")), "qw", setOf(EnglishLongPressGroup.DIGITS))!!
        assertEquals(listOf("Q", "W", "q", "w", "1", "2"), merged.values.map { it.label })
    }

    @Test fun itemsOutsideTheGroupsStay() {
        val custom = EnglishLongPress.apply(config(listOf("a", "A", "★", "à")), "a", setOf(EnglishLongPressGroup.PINYIN_TONES))!!
        assertEquals(listOf("a", "A", "★", "ā", "á", "ǎ", "à"), custom.values.map { it.label })
    }

    @Test fun groupItemsAreSingleNonAsciiCharacters() {
        for (g in EnglishLongPressGroup.entries) for (c in 'a'..'z') for (item in g.itemsFor(c, c)) {
            assertEquals("$g $c $item", 1, item.codePointCount(0, item.length))
            assertTrue("$g $c $item 不该是 ASCII 字母（会和大小写撞）", g == EnglishLongPressGroup.DIGITS || item[0].code > 0x7F)
        }
    }

    @Test fun storedValueRoundTrips() {
        assertEquals(EnglishLongPress.DEFAULT, EnglishLongPress.decode(null))
        assertEquals(emptySet<EnglishLongPressGroup>(), EnglishLongPress.decode(""))
        val all = EnglishLongPressGroup.entries.toSet()
        assertEquals(all, EnglishLongPress.decode(EnglishLongPress.encode(all)))
        assertEquals(setOf(EnglishLongPressGroup.DIGITS), EnglishLongPress.decode("DIGITS,GONE"))
        assertTrue(EnglishLongPress.isValidStored("WESTERN,PINYIN_TONES"))
        assertTrue(!EnglishLongPress.isValidStored("WESTERN,x"))
    }
}
