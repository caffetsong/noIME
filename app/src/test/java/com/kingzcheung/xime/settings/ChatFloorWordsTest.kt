package com.kingzcheung.xime.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 被聊天混合误压的常用词提回来了（data/cyime_chat_floor.tsv），而且排在压过它们的冷僻词前面。
 * 2026-12-23：九键打 riben 先出「私奔」、laile 先出「开了、开课、来客」，对哇、妈耶根本没有这个候选。
 */
class ChatFloorWordsTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            File(dir, rel).takeIf { it.exists() }?.let { return it }
            File(dir, "app/$rel").takeIf { it.exists() }?.let { return it }
            dir = dir.parentFile
        }
        error("missing $rel")
    }

    private val weights: Map<String, Int> by lazy {
        val result = HashMap<String, Int>()
        for (name in listOf("cn_dicts/base", "cn_dicts/ext", "cyime_terms")) {
            repoFile("build/generated/chinese-assets/rime_ice/$name.dict.yaml").forEachLine { line ->
                val f = line.split('\t')
                if (f.size == 3 && !line.startsWith("#")) f[2].toIntOrNull()?.let { result.merge(f[0] + "\t" + f[1], it, ::maxOf) }
            }
        }
        result
    }

    private fun weight(text: String, code: String) = weights["$text\t$code"] ?: 0

    @Test fun `every listed word reaches its weight`() {
        val rows = repoFile("data/cyime_chat_floor.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        assertTrue("${rows.size}", rows.size in 5000..15000)
        for ((text, code, floor) in rows) {
            assertTrue("$text $code", code.split(' ').size == text.length && code.all { it in 'a'..'z' || it == ' ' })
            assertTrue("$text ${weight(text, code)}", weight(text, code) >= floor.toInt())
        }
    }

    @Test fun `everyday words outweigh the rare words on the same nine keys`() {
        // 同一串九键数字上，几对常用词和同码的冷僻词。（谁排第一还看词组模型：「日本」的权重没超过「私奔」，也排第一，这里测不到。）
        for ((common, rare) in listOf(
            ("来了" to "lai le") to ("来客" to "lai ke"),
            ("该死" to "gai si") to ("嗨皮" to "hai pi"),
            ("陆军" to "lu jun") to ("绿萝" to "lv luo"),
            ("点赞" to "dian zan") to ("电玩" to "dian wan"),
            ("混蛋" to "hun dan") to ("活到" to "huo dao"),
            ("生效" to "sheng xiao") to ("声线" to "sheng xian"),
            ("改革" to "gai ge") to ("海哥" to "hai ge"),
        )) assertTrue("$common $rare", weight(common.first, common.second) > weight(rare.first, rare.second))
    }

    @Test fun `words chat says clearly more come before the others on the same keys`() {
        // 2026-12-24：同一串键上聊天里明显更常说的两字词排到前面；书面里常用得多的不让。
        for ((common, other) in listOf(
            ("老师" to "lao shi") to ("考试" to "kao shi"),
            ("哭了" to "ku le") to ("旅客" to "lv ke"),
            ("骂人" to "ma ren") to ("那人" to "na ren"),
            ("午安" to "wu an") to ("预案" to "yu an"),
            ("谈谈" to "tan tan") to ("探讨" to "tan tao"),
            ("带走" to "dai zou") to ("带有" to "dai you"),
            ("小组" to "xiao zu") to ("咸鱼" to "xian yu"),
            ("建立" to "jian li") to ("剪辑" to "jian ji"),
            ("行李" to "xing li") to ("英里" to "ying li"),
            ("概括" to "gai kuo") to ("海伦" to "hai lun"),
        )) assertTrue("$common $other", weight(common.first, common.second) > weight(other.first, other.second))
    }

    @Test fun `a character and a particle can be typed as one`() {
        for ((text, code) in listOf("没啊" to "mei a", "对哇" to "dui wa", "妈耶" to "ma ye", "早呀" to "zao ya", "赞啊" to "zan a", "哎呦" to "ai you"))
            assertTrue(text, weight(text, code) >= 500)
        // 词典里没有、常整条单独发出去的两字说法（2026-12-24）。
        for ((text, code) in listOf("生快" to "sheng kuai", "好赞" to "hao zan", "为毛" to "wei mao", "哦豁" to "o huo", "年了" to "nian le"))
            assertTrue(text, weight(text, code) in 500..3000)
        // 不抢更常说的。
        assertTrue(weight("对哇", "dui wa") < weight("对吗", "dui ma"))
    }
}
