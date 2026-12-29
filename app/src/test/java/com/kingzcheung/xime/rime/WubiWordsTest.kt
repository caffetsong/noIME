package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 五笔 86、98 补的常用词：只补空码，不动原来打得出的；接进码表时不碰用户自己加过词的文件。 */
class WubiWordsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rows(file: File) = file.readLines().dropWhile { it != "..." }.drop(1)
        .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }.filter { it.size >= 2 }

    @Test fun `words only fill empty codes and leave three key first candidates alone`() {
        for ((added, tables, sample) in listOf(
            Triple("cyime_wubi86_words", listOf("wubi86", "wubi86_extra"), mapOf("我要" to "trsv", "一个人" to "gwww")),
            Triple("cyime_wubi98_words", listOf("wubi98"), mapOf("我要" to "trsv", "给你" to "xwwq")),
        )) {
            val words = rows(File("src/main/assets/rime_chinese/$added.dict.yaml"))
            val taken = tables.flatMap { rows(File("src/main/assets/rime/$it.dict.yaml")) }.map { it[1].trim() }.toSet()
            val firstOfThree = taken.filter { it.length >= 3 }.groupBy { it.take(3) }.mapValues { it.value.min() }
            assertTrue(words.size > 3000)
            for ((word, code) in words) {
                assertEquals(word, 4, code.length)
                assertFalse("$word $code 原来就有字词", code in taken)
                firstOfThree[code.take(3)]?.let { assertTrue("$word $code 会顶掉三码首选", code > it) }
            }
            val codes = words.associate { it[0] to it[1] }
            for ((word, code) in sample) assertEquals(code, codes[word])
        }
    }

    @Test fun `the bundled wubi 98 table gets its import block`() {
        val dir = folder.newFolder()
        File(dir, "cyime_wubi98_words.dict.yaml").writeText("---\nname: cyime_wubi98_words\n...\n给你\txwwq\n")
        val head = File("src/main/assets/rime/wubi98.dict.yaml").useLines { it.take(40).toList() }.joinToString("\n", postfix = "\n")
        val dict = File(dir, "wubi98.dict.yaml").apply { writeText(head) }
        assertTrue(RimeConfigHelper.importWubiWords(dir))
        assertEquals(head.replace("name: wubi98\n", "name: wubi98\nimport_tables:\n  - cyime_wubi98_words\n"), dict.readText())
        assertFalse(RimeConfigHelper.importWubiWords(dir))
        // 市场下载的五笔 98 是另一份码表，不碰。
        dict.writeText("---\nname: wubi98\nversion: \"1\"\n...\n工\ta\n")
        assertFalse(RimeConfigHelper.importWubiWords(dir))
    }

    private fun install(dict: String): File = folder.newFolder().also { dir ->
        File(dir, "wubi86.dict.yaml").writeText(dict)
        File(dir, "wubi86_extra.dict.yaml").writeText("---\nname: x\n...\n我加的词\tabcd\n")
        File(dir, "cyime_wubi86_words.dict.yaml").writeText("---\nname: cyime_wubi86_words\n...\n我要\ttrsv\n")
    }

    @Test fun `the import line is added once and everything else stays`() {
        for (newline in listOf("\n", "\r\n")) {
            val head = "---\nname: wubi86\nsort: original\nimport_tables:\n  - wubi86_extra"
            val tail = "\nencoder:\n  rules: []\n...\n工\ta\nwubi86_extra\tzzzz\n"
            val dir = install((head + tail).replace("\n", newline))
            assertTrue(RimeConfigHelper.importWubiWords(dir))
            assertEquals((head + "\n  - cyime_wubi86_words" + tail).replace("\n", newline), File(dir, "wubi86.dict.yaml").readText())
            assertFalse(RimeConfigHelper.importWubiWords(dir))
            assertTrue("我加的词" in File(dir, "wubi86_extra.dict.yaml").readText())
            assertEquals(3, dir.listFiles()!!.size)
        }
    }

    @Test fun `other tables with the same name are left alone`() {
        val official = "---\nname: wubi86\nsort: by_weight\n...\n工\ta\t99\n"
        val dir = install(official)
        assertFalse(RimeConfigHelper.importWubiWords(dir))
        assertEquals(official, File(dir, "wubi86.dict.yaml").readText())
        // 有不是 UTF-8 的字节时一个字节都不动。
        val odd = install("")
        val raw = "---\nname: wubi86\nimport_tables:\n  - wubi86_extra\n...\n".toByteArray() + byteArrayOf(0xB9.toByte(), 9, 97, 10)
        File(odd, "wubi86.dict.yaml").writeBytes(raw)
        assertFalse(RimeConfigHelper.importWubiWords(odd))
        assertTrue(raw.contentEquals(File(odd, "wubi86.dict.yaml").readBytes()))
        // 文件头很长、要引的那行在 1024 个字以外也不加第二遍。
        val long = install("---\nname: wubi86\nimport_tables:\n  - wubi86_extra\n# ${"说明".repeat(600)}\n  - cyime_wubi86_words\n...\n")
        assertFalse(RimeConfigHelper.importWubiWords(long))
        // 补充词没装上时不加，免得码表引一个没有的文件。
        val without = install("---\nname: wubi86\nimport_tables:\n  - wubi86_extra\n...\n")
        File(without, "cyime_wubi86_words.dict.yaml").delete()
        assertFalse(RimeConfigHelper.importWubiWords(without))
    }
}
