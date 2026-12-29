package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 九键双拼（DoublePinyinScheme.t9Schema 生成）和九键全拼（t9_pinyin.schema.yaml）的候选过滤器要一致：
 * 设置里的表情、符号名、化学式、繁体输出在九键全拼上有，九键双拼上也得有（#1070：九键双拼候选不出表情）。
 * 九键全拼加了新过滤器，这里会失败，直到九键双拼也加上，或在 [EXCEPTIONS] 写明为什么不加。
 */
class T9DoublePinyinOutputParityTest {
    private companion object {
        /** 九键全拼有、九键双拼故意不加的过滤器：它们按全拼的数字编码或全拼读音认输入，双拼的两键数字码对不上。 */
        val EXCEPTIONS = mapOf(
            "lua_filter@*cyime_rare_order" to "生僻字排序跟 cyime_rare_chars 翻译器走，九键双拼没有这个翻译器（它按全拼数字码查表）",
            "cyime_datetime" to "时间日期跟 t9_date_translator 走，快捷码按全拼数字码认（sj rq），九键双拼的码不同",
            "lua_filter@*cyime_greek_letters" to "希腊字母名按全拼读音或全拼数字码比对，九键双拼的两键数字码对不上",
        )
    }

    private fun repoFile(rel: String): File =
        listOf(File("."), File("app"), File("..")).map { File(it, rel) }.firstOrNull { it.exists() }
            ?: error("file not found: $rel")

    private fun filters(schema: String): List<String> =
        schema.substringAfter("\n  filters:\n").lineSequence()
            .takeWhile { it.startsWith("    ") }
            .map { it.trim() }.filter { it.startsWith("- ") }
            .map { it.removePrefix("- ").substringBefore(" #").trim() }.toList()

    @Test fun nineKeyDoublePinyinHasEveryOutputFilterOfNineKeyPinyin() {
        val pinyin = filters(repoFile("src/main/assets/rime_chinese/t9_pinyin.schema.yaml").readText())
        assertTrue(pinyin.isNotEmpty())
        for (scheme in DoublePinyinScheme.BUILTINS) {
            val double = filters(scheme.t9Schema())
            val missing = pinyin.filter { it !in double && it !in EXCEPTIONS }
            assertEquals("${scheme.id} 九键双拼少了九键全拼的过滤器（加上，或写进 EXCEPTIONS 并说明原因）", emptyList<String>(), missing)
            // 同一组过滤器的先后和九键全拼一样（表情在符号名前、繁体在最后）。
            assertEquals(scheme.id, pinyin.filter { it in double }, double.filter { it in pinyin })
        }
        // 例外里写的过滤器九键全拼真的有，删了要同步删例外。
        for (name in EXCEPTIONS.keys) assertTrue(name, name in pinyin)
    }

    @Test fun nineKeyDoublePinyinHasTheSettingSwitchesAndTables() {
        for (scheme in DoublePinyinScheme.BUILTINS) {
            val text = scheme.t9Schema()
            assertTrue(scheme.id, text.contains("  - name: emoji\n    reset: 0\n"))
            assertTrue(scheme.id, text.contains("  - name: traditionalization\n"))
            assertTrue(scheme.id, text.contains("\nemoji:\n  option_name: emoji\n  opencc_config: emoji.json\n"))
            assertTrue(scheme.id, text.contains("\ncyime_emoji_all:\n  option_name: cyime_emoji_all\n  opencc_config: cyime_emoji_all.json\n"))
            assertTrue(scheme.id, text.contains("\ncyime_chemistry:\n  option_name: cyime_chemical_formulas\n"))
            assertTrue(scheme.id, text.contains("\ntraditionalize:\n  option_name: traditionalization\n  opencc_config: cyime_s2tw.json\n"))
            assertTrue(scheme.id, text.contains("\ntraditionalize_user:\n  option_name: traditionalization\n  opencc_config: cyime_s2tw_user.json\n"))
        }
    }
}
