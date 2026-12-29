package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 退格删掉错词、原样重打：从自己上屏过的字里认出删掉的是哪几个（[RemovedText]）。 */
class RemovedTextTest {
    /** 一个输入框，键盘照平时那样读、上屏、退格。 */
    private class Box(var text: String = "", var caret: Int = text.length) {
        val removed = RemovedText()
        /** 上次上屏或移光标以后真删掉的字。 */
        var real: String? = null
        /** 删过以后又换过地方，还没上屏。 */
        var moved = false
        private var at = -1
        fun read(): String? = removed.read(text.substring(0, caret).takeLast(48), 48, text.substring(caret).take(EditorTextMemory.AFTER))
        fun type(word: String): String? {
            val gone = read()
            assertEquals("asked twice", gone, read())
            text = text.substring(0, caret) + word + text.substring(caret); caret += word.length
            removed.committed(word); removed.selected(false, caret); real = null; moved = false
            return gone
        }
        fun back(count: Int) = repeat(count) {
            real = (if (at == caret) real.orEmpty() else "").let { text[caret - 1] + it }
            text = text.removeRange(caret - 1, caret); caret--; at = caret
            removed.erased(1); removed.selected(false, caret)
        }
        fun tap(at: Int) { caret = at; removed.selected(false, at); moved = moved || real != null; real = null }
        /** 发出去，应用把输入框清空。 */
        fun send() { text = ""; caret = 0; removed.selected(false, 0); moved = moved || real != null; real = null }
    }

    @Test fun `the word deleted at the end`() {
        val box = Box()
        assertNull(box.type("我们下午去"))
        assertNull(box.type("参观"))
        box.back(2)
        assertEquals("参观", box.type("餐馆"))
        assertNull(box.type("吃饭"))
        box.back(4)
        assertEquals("餐馆吃饭", box.type("餐厅"))
    }

    @Test fun `the word deleted in the middle, and another one after it`() {
        val box = Box()
        for (word in listOf("我们下午去", "参观", "吃饭", "然后去看电影怎么样")) box.type(word)
        box.tap(7); box.back(2)
        assertEquals("参观", box.type("餐馆"))
        box.tap(9); box.back(2)
        assertEquals("吃饭", box.type("痴汉"))
        box.tap(box.text.length); box.back(3)
        assertEquals("怎么样", box.type("怎样"))
    }

    @Test fun `the very first word, and a word selected to be replaced`() {
        val box = Box()
        box.type("参观"); box.back(2)
        assertEquals("参观", box.read())
        box.type("餐馆"); box.type("在哪里")
        box.removed.selected(true, 0)
        assertEquals("餐馆", box.removed.read("", 48, "在哪里"))
    }

    @Test fun `a message sent is not deleted`() {
        val box = Box()
        box.type("好的"); box.type("没问题")
        box.send()
        assertNull(box.type("好的"))
        box.send()
        // 空框里多按的退格什么也没删。
        repeat(3) { box.removed.erased(1) }
        assertNull(box.type("好的"))
    }

    @Test fun `elsewhere, or text changed by somebody else`() {
        val box = Box("别人写的一大段话，放在这里，后面还有很长很长的一段", 4)
        assertNull(box.type("了"))
        box.tap(18); box.back(2)
        assertNull(box.type("是"))
        // 自己没删，字却少了。
        val other = Box()
        other.type("我们下午去"); other.type("参观")
        other.text = "我们下午去"; other.caret = 5
        assertNull(other.type("餐馆"))
    }

    @Test fun `too long to be one word put right`() {
        val box = Box()
        repeat(4) { box.type("一二三四五六七") }
        box.back(20)
        assertNull(box.type("一二"))
    }

    @Test fun `any order of typing, deleting and moving never throws and stays bounded`() {
        val random = java.util.Random(1226)
        val box = Box()
        var found = 0
        repeat(20_000) {
            when (random.nextInt(6)) {
                0, 1 -> box.type(String(CharArray(1 + random.nextInt(4)) { '一' + random.nextInt(60) }))
                2, 3 -> box.back(minOf(box.caret, random.nextInt(4)))
                4 -> box.tap(random.nextInt(box.text.length + 1))
                else -> if (random.nextInt(20) == 0) box.send()
            }
            // 说得出时说的就是真删掉的（中间读不出过一次的，只说之后删的那一段）。
            val gone = box.read()
            if (gone != null && !box.moved) {
                found++
                assertEquals("真删掉的是 ${box.real}", gone, box.real.orEmpty().take(gone.length))
            }
        }
        check(found > 1000) { found }
    }

    @Test fun `password boxes and incognito keep nothing`() {
        val box = Box()
        box.removed.started(enabled = false)
        box.type("参观"); box.back(2)
        assertNull(box.read())
        box.removed.started(enabled = true)
        com.kingzcheung.xime.settings.IncognitoState.manual = true
        try {
            box.type("参观"); box.back(2)
            assertNull(box.read())
        } finally { com.kingzcheung.xime.settings.IncognitoState.manual = false }
        assertNull(box.read())
    }

    @Test fun `what follows could not be read this time, and is the next`() {
        val box = Box()
        box.type("我们下午去"); box.type("参观"); box.back(2)
        assertNull(box.removed.read(box.text, 48, null))
        assertEquals("参观", box.read())
    }
}
