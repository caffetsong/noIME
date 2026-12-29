package com.kingzcheung.xime.data

import org.junit.Assert.*
import org.junit.Test

class KaomojiDataTest {
    @Test fun deleteFindsOneCompleteBuiltInOrPersonalFaceAtTheCursor() {
        for (face in KaomojiData.categories.flatMap { it.faces }) {
            val before = "正文$face".takeLast(KaomojiData.maxFaceLength)
            assertEquals(face, KaomojiData.faceBeforeCursor(before, face))
        }
        val custom = "( ᗜ ⩊ ᗜ )☆"
        assertEquals(custom, KaomojiData.faceBeforeCursor("正文$custom", custom, listOf(custom)))
        assertEquals(custom, KaomojiData.faceBeforeCursor("正文$custom", null, listOf(custom)))
        assertEquals(":-)", KaomojiData.faceBeforeCursor("正文o:-)", ":-)"))
        assertEquals("o:-)", KaomojiData.faceBeforeCursor("正文o:-)", "o:-)"))
        assertEquals(":-)", KaomojiData.faceBeforeCursor("hello:-)", null))
        assertEquals("(･o･;)", KaomojiData.faceBeforeCursor("正文(･o･;)", null))
        assertEquals("^_^", KaomojiData.faceBeforeCursor("正文:-)^_^", ":-)"))
        assertNull(KaomojiData.faceBeforeCursor("正文(*´▽｀*", "(*´▽｀*)"))
        assertNull(KaomojiData.faceBeforeCursor("正文", "正文"))
        assertNull(KaomojiData.faceBeforeCursor(null, ":-)"))
    }

    @Test fun catalogHasModernCategoriesDistinctValidUnicodeStringsAndDemotedActionTabs() {
        val names = KaomojiData.categories.map { it.name }
        val faces = KaomojiData.categories.flatMap { it.faces }
        assertEquals(28, KaomojiData.categories.size)
        assertTrue("Expected >= 1100 distinct kaomojis, got ${faces.size}", faces.size >= 1100)
        assertEquals(faces.size, faces.distinct().size)
        // 首项固定保留「流行」与全角括号 Fumo。
        assertEquals("流行", KaomojiData.categories.first().name)
        assertEquals("\uFF08 \u15DC \u2038 \u15DC \uFF09", KaomojiData.categories.first().faces.first())
        assertEquals(listOf("流行", "Fumo", "极简", "无语", "委屈", "开心", "害羞", "动物"), names.take(8))
        assertEquals(listOf("摊手耸肩", "反对", "玩耍", "跳舞", "展示肌肉", "方向", "掀桌子"), names.takeLast(7))
        val byName = KaomojiData.categories.associateBy { it.name }
        assertTrue(byName.getValue("Fumo").faces.size in 50..100)
        assertTrue(byName.getValue("极简").faces.size >= 80)
        assertTrue(byName.getValue("无语").faces.size in 50..90)
        assertTrue(byName.getValue("委屈").faces.size in 50..90)
        assertTrue(byName.getValue("开心").faces.size in 50..90)
        assertTrue(faces.all { it.isNotBlank() && '\n' !in it && '\uFFFD' !in it && '\u2060' !in it })
        val rejected = faces.filterNot(PersonalKaomoji::isValidKaomoji)
        assertTrue("Built-in faces failed PersonalKaomoji validator: $rejected", rejected.isEmpty())
        assertNotEquals(RecentUsageStore.KEY_RECENT_EMOJIS, RecentUsageStore.KEY_RECENT_KAOMOJI)
        val face = "(づ｡◕‿‿◕｡)づ"
        assertEquals(listOf(face, "(T_T)"), RecentUsageStore.record(listOf("(T_T)", face), face))
    }
}
