package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微软双拼（ing 在分号上）：26 键第二排补一个分号键；已有分号或排不下时保持原样。 */
class SemicolonKeyRowsTest {
    private val qwerty = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row -> row.map(Char::toString) }

    @Test fun qwertyGetsASemicolonAfterL() {
        val rows = KeysConfigHelper.withSemicolonKey(qwerty)
        assertEquals(qwerty[1] + ";", rows[1])
        assertEquals(listOf(qwerty[0], qwerty[2]), listOf(rows[0], rows[2]))
        assertEquals(rows, KeysConfigHelper.withSemicolonKey(rows))
    }

    @Test fun fullOrUnusualRowsStayAsTheyAre() {
        val colemak = listOf("qwfpgjluy;", "arstdhneio", "zxcvbkm").map { row -> row.map(Char::toString) }
        assertEquals(colemak, KeysConfigHelper.withSemicolonKey(colemak))
        val honeycomb = listOf("qwerty", "uiopasd", "fghjkl", "zxcvbnm").map { row -> row.map(Char::toString) }
        assertEquals(honeycomb, KeysConfigHelper.withSemicolonKey(honeycomb))
    }

    @Test fun middleRowSemicolonDefaultsOnForMicrosoftShuangpinAndFollowsSwitchElsewhere() {
        // 内置微软双拼（double_pinyin_microsoft）与导入 Rime 微软双拼（double_pinyin_mspy）默认开启中排分号键（ing 未放到 Shift 时），放到 Shift 时隐藏。
        for (ms in listOf(DoublePinyinScheme.MICROSOFT_ID, "double_pinyin_mspy")) {
            assertTrue(KeysConfigHelper.hasMiddleRowSemicolon(ms, semicolonOnShiftSetting = false, qwertySemicolonSetting = false))
            assertFalse(KeysConfigHelper.hasMiddleRowSemicolon(ms, semicolonOnShiftSetting = true, qwertySemicolonSetting = false))
            assertFalse(KeysConfigHelper.hasMiddleRowSemicolon(ms, semicolonOnShiftSetting = true, qwertySemicolonSetting = true))
        }
        // 全拼与其他双拼由统一的「中排显示分号键」独立控制。
        assertFalse(KeysConfigHelper.hasMiddleRowSemicolon("rime_ice", semicolonOnShiftSetting = false, qwertySemicolonSetting = false))
        assertTrue(KeysConfigHelper.hasMiddleRowSemicolon("rime_ice", semicolonOnShiftSetting = false, qwertySemicolonSetting = true))
        assertFalse(KeysConfigHelper.hasMiddleRowSemicolon("double_pinyin_flypy", semicolonOnShiftSetting = false, qwertySemicolonSetting = false))
        assertTrue(KeysConfigHelper.hasMiddleRowSemicolon("double_pinyin_flypy", semicolonOnShiftSetting = false, qwertySemicolonSetting = true))
    }
}
