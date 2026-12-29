package com.kingzcheung.xime.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 门禁（12-08 他：搜「笔画筛选」找不到，设置项其实在）：设置页上的每一行都要能搜到。
 *
 * 扫 ui/settings 下所有页面源码（[SettingsRowScanner]），每个开关、条目、选择行、带定位的滑条，
 * 标题都必须是索引里某一条的标题、定位名或所在组；不该搜到的写进 [SettingsSearchExempt] 并写理由。
 * 新加、改名、合并设置后没同步索引，这里直接失败，并列出是哪个文件哪一行。
 */
class SettingsSearchCoverageTest {
    private val rows by lazy {
        val dir = File("src/main/java/com/kingzcheung/xime/ui/settings")
        SettingsRowScanner.scan(dir.listFiles { f -> f.extension == "kt" }!!.associate { it.name to it.readText() })
    }
    private val covered by lazy {
        SettingsSearchIndex.flatMap { listOfNotNull(it.title, it.anchor, it.section) }.toSet()
    }

    @Test fun scannerSeesThePages() {
        // 扫描器坏了（一行都认不出）时这一条先失败，免得下面「全都搜得到」是假的。
        assertTrue("只认出 ${rows.size} 行", rows.size > 250)
        val keys = rows.mapNotNull { it.key }.toSet()
        for (k in listOf("候选页笔画按钮", "声调筛选", "点按振动", "工具快捷键", "深色遮罩", "拂动提示")) assertTrue("没认出「$k」", k in keys)
    }

    @Test fun everySettingRowIsSearchable() {
        val missing = rows.filter { it.key != null && it.key !in covered && it.key !in SettingsSearchExempt.rows }
        assertTrue("这些设置搜不到，在 SettingsSearch.kt 补一条（不该搜到的写进 SettingsSearchExempt 并写理由）：\n" +
            missing.joinToString("\n"), missing.isEmpty())
    }

    @Test fun everyBuiltTitleIsSearchableOrExplained() {
        val dynamic = rows.filter { it.key == null }
        val unknown = dynamic.filter {
            it.dynamicId !in SettingsSearchExempt.dynamicTitles && it.dynamicId !in SettingsSearchExempt.dynamicReasons
        }
        assertTrue("这些行的标题是拼出来的，在 SettingsSearchExempt 里列出它可能的标题或写明不搜的理由：\n" +
            unknown.joinToString("\n") { it.dynamicId }, unknown.isEmpty())
        val missing = SettingsSearchExempt.dynamicTitles.flatMap { (id, titles) -> titles().filter { it !in covered }.map { "$id → $it" } }
        assertTrue("这些标题搜不到：\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test fun exemptionsAreStillOnThePages() {
        val keys = rows.mapNotNull { it.key }.toSet()
        val ids = rows.filter { it.key == null }.map { it.dynamicId }.toSet()
        val stale = SettingsSearchExempt.rows.keys.filter { it !in keys } +
            (SettingsSearchExempt.dynamicTitles.keys + SettingsSearchExempt.dynamicReasons.keys).filter { it !in ids }
        assertEquals("例外表里这些已经不在页面上了，删掉：", emptyList<String>(), stale)
        val alsoIndexed = SettingsSearchExempt.rows.keys.filter { it in covered }
        assertEquals("例外表里这些其实已经能搜到，删掉：", emptyList<String>(), alsoIndexed)
    }

    @Test fun strokeAndToneFiltersFindTheirSeparateSwitches() {
        assertEquals("候选页笔画按钮", searchSettings("候选页笔画按钮").first().title)
        assertEquals("打拼音时划笔画", searchSettings("打拼音时划笔画").first().title)
        assertEquals("声调筛选", searchSettings("声调筛选").first().title)
    }
}
