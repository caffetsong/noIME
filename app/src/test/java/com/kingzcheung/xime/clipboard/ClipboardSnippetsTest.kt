package com.kingzcheung.xime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 剪贴板记录下的小块（他 12-13，参照微信输入法）：复制一大段后能直接点出一小段上屏。 */
class ClipboardSnippetsTest {
    private fun of(text: String) = ClipboardSnippets.of(text)

    @Test fun linkAndTitleAreSeparate() {
        assertEquals(listOf("https://cyletix.github.io/CyIME/", "官方网站"), of("官方网站 https://cyletix.github.io/CyIME/"))
        assertEquals(listOf("https://cyletix.github.io/CyIME/", "官方网站"), of("官方网站https://cyletix.github.io/CyIME/"))
    }

    @Test fun songListDropsTimestamps() {
        assertEquals(listOf("Phone Kisses", "Maybe", "Novocaine", "magnolia"),
            of("0:00 Phone Kisses 2:02 Maybe 4:50 Novocaine 7:01 magnolia"))
        assertEquals(listOf("晴天", "七里香", "稻香"), of("00:00 晴天\n04:29 七里香\n1:09:30 稻香"))
    }

    @Test fun linksLoseTrackingButStayWhole() {
        assertEquals(listOf("https://www.bilibili.com/video/BV1xx411c7mD?p=2", "测试视频"),
            of("【测试视频】 https://www.bilibili.com/video/BV1xx411c7mD?p=2&spm_id_from=333.1007"))
        assertTrue(of("看这个 https://example.com/a?b=1&utm_source=x 不错").contains("https://example.com/a?b=1"))
    }

    @Test fun emailsPhonesAndNumbersStayWhole() {
        val snippets = of("联系人：张三\n电话：138 1234 5678\n邮箱：zhangsan@example.com\n单号 SF1234567890123")
        assertTrue(snippets.toString(), "13812345678" in snippets)
        assertTrue(snippets.toString(), "zhangsan@example.com" in snippets)
        assertTrue(snippets.toString(), "张三" in snippets)
        // 冒号前的标签不给
        assertTrue(snippets.toString(), "电话" !in snippets && "邮箱" !in snippets && "联系人" !in snippets)
        // 连着字母的单号不拆半截
        assertTrue(snippets.none { it == "1234567890123" })
    }

    @Test fun datesAndShortNumbersAreNotSnippets() {
        val snippets = of("2024-12-13 开会，地点 3 楼 301，带上 vibe coding 的资料")
        assertTrue(snippets.toString(), snippets.none { it.any(Char::isDigit) && it.all { c -> c.isDigit() || c == '-' } })
        assertTrue(snippets.toString(), "vibe coding" in snippets)
    }

    @Test fun mixedLongSentenceGivesOnlyEnglishPhrases() {
        assertEquals(listOf("vibe coding"), of("最近我在用vibe coding写代码感觉效率高了不少"))
    }

    @Test fun shortChinesePhrasesAndNames() {
        assertEquals(listOf("张三", "李四", "王五"), of("张三、李四、王五"))
        assertEquals(listOf("北京市朝阳区", "建国路88号"), of("北京市朝阳区，建国路88号"))
    }

    @Test fun nothingWhenOnlyTheWholeText() {
        assertEquals(emptyList<String>(), of("time machine"))
        assertEquals(emptyList<String>(), of("你好"))
        assertEquals(emptyList<String>(), of("https://example.com/path"))
        assertEquals(emptyList<String>(), of("今天天气很好我们一起去公园散步吧然后去吃饭"))
    }

    @Test fun longEnglishSentencesAreNotSnippets() {
        assertEquals(emptyList<String>(), of("Note: the quick brown fox jumps over the lazy dog again and again"))
        assertEquals(listOf("Phone Kisses"), of("Title: Phone Kisses"))
    }

    @Test fun listMarkersAreDropped() {
        assertEquals(listOf("苹果", "香蕉", "Orange juice"), of("1. 苹果\n2. 香蕉\n3. Orange juice"))
    }

    @Test fun atMostTwelveInTextOrder() {
        val many = (1..30).joinToString("，") { "第${it}项" }
        assertTrue(of(many).size <= ClipboardSnippets.MAX_SNIPPETS)
    }

    @Test fun versionNumbersAndDomainsAreNotCut() {
        assertTrue(of("更新到 v1.16.11 了，下载 github.com 上的包").contains("v1.16.11"))
    }

    @Test fun trailingLinkRanksFirstAheadOfManyPhrasesAndKeepsDecimalPrefix() {
        val douyin = "1.28 复制打开抖音，看看【板鸭象棋的作品】公园大爷统一的“过宫炮”有弱点？怎么破解呢？象棋网战实战讲解！ https://v.douyin.com/_Sj123456/"
        val snippets = of(douyin)
        assertEquals("https://v.douyin.com/_Sj123456/", snippets.first())
        assertTrue(snippets.toString(), "1.28 复制打开抖音" in snippets)
        assertTrue(snippets.toString(), "28 复制打开抖音" !in snippets)

        // 即使前面短语超过 MAX_SNIPPETS，末尾链接也不会被裁掉
        val manyPhrasesWithLink = (1..20).joinToString("，") { "第${it}项" } + " https://example.com/tail"
        val capped = of(manyPhrasesWithLink)
        assertEquals(ClipboardSnippets.MAX_SNIPPETS, capped.size)
        assertEquals("https://example.com/tail", capped.first())
    }
}
