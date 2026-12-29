package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 「候选里显示表情」（默认关）：26 键雾凇方案自带表情过滤，九键、14 键方案补上同一个过滤和开关（GitHub #2）。 */
class CandidateEmojiSchemaTest {
    private val chinese = File("src/main/assets/rime_chinese")

    @Test fun nineAndFourteenKeySchemasCarryTheEmojiFilterOffByDefault() {
        for (name in listOf("t9_pinyin", "pinyin_14jian", "double_pinyin_flypy_14jian")) {
            val text = File(chinese, "$name.schema.yaml").readText()
            assertTrue(name, text.contains("  - name: emoji\n    reset: 0\n"))
            // 表情排在繁体转换前面，开着繁体输出时词仍会转成正体，表情原样保留（与雾凇 26 键同序）。
            val emoji = text.indexOf("    - simplifier@emoji\n")
            assertTrue(name, emoji >= 0 && emoji < text.indexOf("    - simplifier@traditionalize\n"))
            assertTrue(name, text.contains("\nemoji:\n  option_name: emoji\n  opencc_config: emoji.json\n"))
        }
    }

    @Test fun rimeIceKeepsItsEmojiFilterAndTable() {
        val root = File("build/generated/chinese-assets/rime_ice")
        assertTrue(File(root, "rime_ice.schema.yaml").readText().contains("    - simplifier@emoji"))
        assertTrue(File(root, "opencc/emoji.json").isFile)
        assertTrue(File(root, "opencc/emoji.txt").isFile)
        assertTrue(File(root, "opencc/others.txt").isFile)
    }

    /** #496：表情开关只出表情。others.txt（月份英文、偏旁、数学符号）不再挂在表情上，表情表里也没有货币和 © ® ™。 */
    @Test fun emojiFilterGivesOnlyEmoji() {
        val root = File("build/generated/chinese-assets/rime_ice/opencc")
        val config = File(root, "emoji.json").readText()
        assertTrue(config.contains("emoji.txt") && !config.contains("others.txt"))
        val rows = File(root, "emoji.txt").readLines().filter { '\t' in it }.associate { row ->
            row.substringBefore('\t') to row.substringAfter('\t').split(' ').drop(1)
        }
        assertTrue(rows.getValue("开心").isNotEmpty())
        assertTrue("人民币" !in rows && "版权符号" !in rows)
        assertTrue(rows.values.flatten().none { it in setOf("¥", "$", "€", "£", "©", "®", "™") })
    }

    /**
     * 12-16 Cyletix：打 xuanfu 第三个出 🕴「不常用的全滚蛋」。候选里的表情只读 cyime_emoji.txt，里面只有 Unicode 使用频率
     * 第 0–10 档（中位数以上）的表情；emoji.txt 留全给表情面板搜索。
     */
    @Test fun candidateEmojiAreCommonOnes() {
        val root = File("build/generated/chinese-assets/rime_ice/opencc")
        val config = File(root, "emoji.json").readText()
        assertTrue(config.contains("\"file\": \"cyime_emoji.txt\"") && !config.contains("\"file\": \"emoji.txt\""))
        val group = File("data/emoji_frequency_unicode.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { it.substringAfter('\t').replace("\uFE0F", "") to it.substringBefore('\t').toInt() }
        val rows = File(root, "cyime_emoji.txt").readLines().filter { '\t' in it }.associate { row ->
            row.substringBefore('\t') to row.substringAfter('\t').split(' ').drop(1)
        }
        // 悬浮 🕴（第 11 档）、奶茶 🧋（2019 年后的新表情，没有频率数据）不跟表情；常用的照旧。
        assertTrue("悬浮" !in rows && "奶茶" !in rows)
        assertTrue(rows.getValue("开心").contains("😄") && rows.getValue("点赞").contains("👍"))
        // 肤色、性别合并到频率表里的同一个表情上（捂脸 🤦‍♂️ 算 🤦）。
        assertTrue(rows.getValue("捂脸").isNotEmpty())
        val plainOnes = rows.values.flatten().map { it.replace("\uFE0F", "") }
            .filter { "\u200D" !in it && it.codePoints().noneMatch { c -> c in 0x1F3FB..0x1F3FF } }
        val newer = File("data/emoji_newer_common.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.replace("\uFE0F", "") }.toSet()
        assertTrue(plainOnes.all { (group[it] ?: 99) <= 10 || it in newer })
        // 频率表（2019）之后的脸、爱心、手势：同类全都常用，补给没有别的表情的词（#1189）。已有表情的词不变。
        for ((word, emoji) in listOf("委屈" to "🥹", "求求" to "🥺", "好热" to "🥵", "敬礼" to "🫡", "打哈欠" to "🥱"))
            assertEquals(emoji, rows.getValue(word).first().replace("\uFE0F", ""))
        assertTrue(rows.values.filter { row -> row.any { it.replace("\uFE0F", "") in newer } }
            .all { row -> row.all { it.replace("\uFE0F", "") in newer } })
        assertTrue("右手" !in rows || rows.getValue("右手").none { it == "🫱" })
        // 常用叫法（app/data/emoji_colloquial_zh.tsv）：打「黑脸」「滑稽」第一个跟 🌚。
        assertTrue(rows.getValue("黑脸").first() == "\uD83C\uDF1A" && rows.getValue("滑稽").first() == "\uD83C\uDF1A")
        // 表情面板搜索用的全表不受影响；「候选显示全部表情」通过 cyime_emoji_all.json 复用全表。
        assertTrue(File(root, "emoji.txt").readLines().any { it.startsWith("悬浮\t") })
        val allConfig = File(root, "cyime_emoji_all.json").readText()
        assertTrue(allConfig.contains("\"file\": \"emoji.txt\"") && !allConfig.contains("others.txt"))
        val ice = File("build/generated/chinese-assets/rime_ice")
        for (name in listOf("rime_ice", "double_pinyin_flypy")) {
            val text = File(ice, "$name.schema.yaml").readText()
            val allIdx = text.indexOf("    - simplifier@cyime_emoji_all\n")
            val commonIdx = text.indexOf("    - simplifier@emoji")
            assertTrue(name, allIdx >= 0 && allIdx < commonIdx)
            assertTrue(name, text.contains("\ncyime_emoji_all:\n  option_name: cyime_emoji_all\n  opencc_config: cyime_emoji_all.json\n"))
        }
        for (name in listOf("t9_pinyin", "pinyin_14jian", "double_pinyin_flypy_14jian", "cyime_zhuyin", "cyime_cangjie",
            "cyime_quick", "stroke", "wubi86", "wubi86_pinyin", "wubi86_trad", "wubi86_trad_pinyin", "wubi98")) {
            val text = File(chinese, "$name.schema.yaml").readText()
            val allIdx = text.indexOf("    - simplifier@cyime_emoji_all\n")
            val commonIdx = text.indexOf("    - simplifier@emoji\n")
            assertTrue(name, allIdx >= 0 && allIdx < commonIdx)
            assertTrue(name, text.contains("\ncyime_emoji_all:\n  option_name: cyime_emoji_all\n  opencc_config: cyime_emoji_all.json\n"))
        }
    }

    /** 英文、西德法意俄越马来韩、日语候选里的表情（tools/emoji/build_emoji_candidates.py）同一条门槛。 */
    @Test fun otherLanguagesCandidateEmojiAreCommonOnes() {
        val group = File("data/emoji_frequency_unicode.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { it.substringAfter('\t').replace("\uFE0F", "") to it.substringBefore('\t').toInt() }
        val tables = File("src/main/assets/emoji").listFiles { f -> f.name.startsWith("emoji_candidates_") }!!.toList()
        assertTrue(tables.size >= 9)
        val emoji = tables.flatMap { table -> table.readLines().filter { '\t' in it }.map { it.substringAfter('\t') } } +
            listOf("cyime_emoji_en.txt", "cyime_emoji_ja.txt").flatMap { name ->
                File("src/main/assets/rime_chinese/opencc/$name").readLines().filter { '\t' in it }
                    .flatMap { it.substringAfter('\t').split(' ').drop(1) }
            }
        val plainOnes = emoji.map { it.replace("\uFE0F", "") }
            .filter { "\u200D" !in it && it.codePoints().noneMatch { c -> c in 0x1F3FB..0x1F3FF } }
        assertTrue(plainOnes.isNotEmpty() && plainOnes.all { (group[it] ?: 99) <= 10 })
    }
}
