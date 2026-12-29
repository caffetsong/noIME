package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 雾凇删掉或压到最低的地名、异形词补回来了（data/cyime_restored_words.tsv），而且排在规范写法后面。 */
class RestoredWordsTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            File(dir, rel).takeIf { it.exists() }?.let { return it }
            File(dir, "app/$rel").takeIf { it.exists() }?.let { return it }
            dir = dir.parentFile
        }
        error("missing $rel")
    }

    /** 词 + 拼音 → 权重，构建出来的几张主词库里最大的。 */
    private val weights: Map<String, Int> by lazy {
        val root = "build/generated/chinese-assets/rime_ice"
        val result = HashMap<String, Int>()
        for (name in listOf("cn_dicts/base", "cn_dicts/ext", "cn_dicts/tencent", "cyime_terms")) {
            repoFile("$root/$name.dict.yaml").forEachLine { line ->
                val f = line.split('\t')
                val weight = f.last().toIntOrNull()
                // tencent 没有拼音那一列（部署时自动注音），只记词。
                if (weight != null && !line.startsWith("#")) result.merge(f.dropLast(1).joinToString("\t"), weight, ::maxOf)
            }
        }
        result
    }

    @Test fun `every restored word reaches its weight`() {
        val rows = repoFile("data/cyime_restored_words.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        assertTrue(rows.size > 1500)
        for ((text, code, weight) in rows) {
            assertTrue("$text $code", code.split(' ').size == text.length && code.all { it in 'a'..'z' || it == ' ' })
            val got = maxOf(weights["$text\t$code"] ?: 0, weights[text] ?: 0)
            assertTrue("$text $got", got >= weight.toInt())
        }
    }

    @Test fun `city names and variant spellings can be typed`() {
        for ((text, code) in listOf("金华" to "jin hua", "湖州" to "hu zhou", "常州" to "chang zhou", "宜兴" to "yi xing",
            "萧山" to "xiao shan", "新竹" to "xin zhu", "六安" to "lu an")) assertTrue(text, (weights["$text\t$code"] ?: 0) >= 300)
        // 另一种写法排在规范写法后面。
        for ((variant, standard) in repoFile("../tools/dictionaries/variant_spellings.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(' ') }) {
            val code = weights.keys.first { it.startsWith("$variant\t") }.substringAfter('\t')
            assertTrue("$variant $standard", weights.getValue("$variant\t$code") <= weights.getValue("$standard\t$code"))
        }
        assertEquals(weights["叫作\tjiao zuo"], weights["叫做\tjiao zuo"])
    }
}
