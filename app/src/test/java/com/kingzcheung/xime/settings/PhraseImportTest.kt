package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** #298：中英混合词、常用串用「我的短语」批量导入；导不进的行列出来。 */
class PhraseImportTest {
    @Test fun gboardExportUsesTheShortcutAsCode() {
        val text = "# Gboard Dictionary version:1\nxmsu\t小米SU7\tzh-CN\nbl\tBootloader模式\tzh-CN\n\t没有快捷码\tzh-CN\n"
        val result = PhraseImport.parse(text)
        assertEquals(listOf(DictEntry("小米SU7", "xmsu"), DictEntry("Bootloader模式", "bl")), result.entries)
        assertEquals(listOf("没有快捷码\tzh-CN"), result.skipped.map { it.trimStart() })
    }

    @Test fun phraseThenCodeWithTabsOrCommas() {
        val text = "﻿B超\tbchao\t5\r\nC罗,cluo\n# 注释\n赛博朋克2077\tsaibo2077\n维生素C\n\n"
        val result = PhraseImport.parse(text)
        assertEquals(listOf(DictEntry("B超", "bchao", 5), DictEntry("C罗", "cluo")), result.entries)
        assertEquals(listOf("赛博朋克2077\tsaibo2077", "维生素C"), result.skipped)
    }

    @Test fun codesAreLowercasedAndExistingPhrasesNotAddedTwice() {
        val parsed = PhraseImport.parse("AI智能体\tAIZNT\nAI智能体\taiznt\n123云盘\tyunpan\n").entries
        assertEquals(listOf(DictEntry("AI智能体", "aiznt"), DictEntry("AI智能体", "aiznt"), DictEntry("123云盘", "yunpan")), parsed)
        val plan = PhraseImport.plan(listOf(DictEntry("123云盘", "yunpan")), parsed.map { PhraseImport.Line(it) })
        assertEquals(listOf(DictEntry("AI智能体", "aiznt")), plan.added)
        assertEquals(1, plan.existing)
        assertEquals(emptyMap<Int, DictEntry>(), plan.updated)
        assertEquals(emptyList<Pair<DictEntry, Int>>(), plan.pins)
    }

    /** 12-01：第四列「固定在第几位」以前读不进来，只认到排序。 */
    @Test fun fourthColumnIsThePlace() {
        val result = PhraseImport.parse("地址\tdz\t\t3\n电话\tdh\t10\t1\n邮箱\tyx\t5\n手机\tsj\t\t28\n备注\tbz\t\tx\n")
        assertEquals(listOf(
            PhraseImport.Line(DictEntry("地址", "dz"), 3),
            PhraseImport.Line(DictEntry("电话", "dh", 10), 1),
            PhraseImport.Line(DictEntry("邮箱", "yx", 5)),
            PhraseImport.Line(DictEntry("手机", "sj")),
            PhraseImport.Line(DictEntry("备注", "bz")),
        ), result.lines)
        assertEquals(2, result.badPlaces)
        // 逗号隔开也一样。
        assertEquals(listOf(PhraseImport.Line(DictEntry("C罗", "cluo"), 2)), PhraseImport.parse("C罗,cluo,,2").lines)
    }

    @Test fun sogouPhraseFilePositionIsThePlace() {
        val text = "; 搜狗拼音输入法 自定义短语\r\ndh,1=电话：12345\nyx,2=a@b.c,d=e\nC,3=维生素C\nzz,0=零\n"
        assertEquals(listOf(
            PhraseImport.Line(DictEntry("电话：12345", "dh"), 1),
            PhraseImport.Line(DictEntry("a@b.c,d=e", "yx"), 2),
            PhraseImport.Line(DictEntry("维生素C", "c"), 3),
            PhraseImport.Line(DictEntry("零", "zz")),
        ), PhraseImport.parse(text).lines)
        // 搜狗导出是带 BOM 的 UTF-16LE。
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, PhraseImport.decode(bytes))
        assertEquals(text, PhraseImport.decode(("\uFEFF" + text).toByteArray()).removePrefix("\uFEFF"))
    }

    /** 已经导过的短语再导一次带位置、带新排序的文件：补上固定、换成新排序，不重复加。 */
    @Test fun reimportPinsAndReordersExistingPhrases() {
        val current = listOf(DictEntry("地址", "dz", 1), DictEntry("电话", "dh"), DictEntry("邮箱", "yx"))
        val lines = PhraseImport.parse("地址\tdz\t9\t2\n电话\tdh\t\t1\n邮箱\tyx\n新的\txd\t\t4\n新的\txd\t7\n").lines
        val plan = PhraseImport.plan(current, lines)
        assertEquals(listOf(DictEntry("新的", "xd", 7)), plan.added)
        assertEquals(mapOf(0 to DictEntry("地址", "dz", 9)), plan.updated)
        assertEquals(listOf(DictEntry("地址", "dz", 9) to 2, DictEntry("电话", "dh") to 1, DictEntry("新的", "xd") to 4), plan.pins)
        assertEquals(1, plan.existing)
    }

    /** 导出再导入原样还原：短语、编码、排序、固定位置、多行短语都在。 */
    @Test fun exportThenImportRestoresEverything() {
        val entries = listOf(DictEntry("地址", "dz", 9), DictEntry("电话", "dh"), DictEntry("邮箱", "yx", 3),
            DictEntry("第一行\u2028第二行", "dhh"), DictEntry("你好", "ni hao"))
        val places = mapOf("dh" to 1, "yx" to 27, "dhh" to 4)
        val text = PhraseImport.export(entries) { places[it.code] }
        assertEquals("# 短语\t编码\t排序\t固定在第几位\n地址\tdz\t9\n电话\tdh\t\t1\n邮箱\tyx\t3\t27\n" +
            "第一行\u2028第二行\tdhh\t\t4\n你好\tni hao\n", text)
        val result = PhraseImport.parse(text)
        assertEquals(entries, result.entries)
        assertEquals(entries.map { places[it.code] }, result.lines.map { it.place })
        assertEquals(emptyList<String>(), result.skipped)
    }

    /** 以前 # 和 ; 开头的短语、带数字的编码导出后再导入就没了。 */
    @Test fun exportKeepsPhrasesThatLookLikeCommentsAndCodesWithDigits() {
        val entries = listOf(DictEntry("#话题#", "ht"), DictEntry(";-)", "wx"), DictEntry("13800138000", "34", 2),
            DictEntry("公司地址", "dz1"), DictEntry("# no comment 之后", "nc"))
        val result = PhraseImport.parse(PhraseImport.export(entries) { null })
        assertEquals(entries, result.entries)
        assertEquals(emptyList<String>(), result.skipped)
        // 别处来的文件照旧：# 和 ; 是注释；Rime 短语表写了 # no comment 以后 # 开头的是短语。
        assertEquals(listOf(DictEntry("地址", "dz")), PhraseImport.parse("#话题#\tht\n; 注释\n地址\tdz\n").entries)
        assertEquals(listOf(DictEntry("#话题#", "ht")), PhraseImport.parse("# 注释\n# no comment\n#话题#\tht\n").entries)
    }

    @Test fun messageListsTheFirstSkippedLines() {
        assertEquals("已导入 2 条短语", PhraseImport.message(2, 0, emptyList()))
        assertEquals("已导入 0 条短语，1 条已经有了，跳过 6 行（没有编码，或编码不是字母）：a、b、c、d、e…",
            PhraseImport.message(0, 1, listOf("a", "b", "c", "d", "e", "f")))
        assertEquals("已导入 1 条短语，2 条改了排序，固定了 3 条，4 条已经有了，1 条的固定位置不在 1–27，没有固定",
            PhraseImport.message(1, 4, emptyList(), updated = 2, pinned = 3, badPlaces = 1))
    }
}
