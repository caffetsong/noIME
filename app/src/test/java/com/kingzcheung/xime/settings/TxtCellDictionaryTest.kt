package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlinx.serialization.json.Json

class TxtCellDictionaryTest {
    private fun code(line: String) = TxtCellDictionary.parseLine(line)?.let { it.word + "|" + it.code }

    // Rows from frost_dict_for_fcitx5.txt, including Python's scientific notation and literal zero.
    private val frost = """
        啊啊 a'a 3.398253139827843e-05
        啊啊啊 a'a'a 0.00011742413465722953
        阿爸 a'ba 4.346602853268172e-06
        行长 hang'zhang 8.219030849816179e-05
        吹塑机 chui'su'ji 6.585761898891168e-08
        起锚机 qi'mao'ji 0.0
    """.trimIndent() + "\n"

    @Test fun frostFcitxRestoresLinearWeightsAndNeverReannotatesValidReadings() {
        val entries = mutableListOf<DictEntry>()
        val text = frost + "行长 hang'zhang 0.0\n行长 xing'zhang 1.9757285696673506e-07\n"
        val summary = TxtCellDictionary.read({ text.byteInputStream() },
            annotator = TxtCellDictionary.Annotator { error("valid pinyin must not be guessed again") }) { entries += it }
        assertEquals(7, summary.count)
        assertEquals(0, summary.skipped)
        assertEquals(listOf(516, 1783, 66, 1248, 1, 0, 3), entries.map { it.weight })
        assertEquals(listOf("hang zhang", "xing zhang"), entries.filter { it.word == "行长" }.map { it.code })
        assertTrue(ScelDictionary.toRime("frost", entries).contains("起锚机\tqi mao ji\t0\n"))
    }

    @Test fun otherFcitxScoresAndOrdinaryTextRemainUnscaled() {
        val other = "示例 shi'li 0.1\n文本 wen'ben -0.1\n你好 ni'hao 0.0\n世界 shi'jie 1.0\n行长 hang'zhang 1e-07\n"
        val entries = TxtCellDictionary.parse(other.toByteArray()).entries
        assertEquals(listOf("shi li", "wen ben", "ni hao", "shi jie", "hang zhang"), entries.map { it.code })
        assertTrue(entries.all { it.weight == 100 })
        val ordinary = TxtCellDictionary.parse("你好 ni'hao 0.5\n世界 shi'jie 0.25\n测试 ce'shi 0.125\n".toByteArray())
        assertTrue(ordinary.entries.all { it.weight == 100 })
    }

    @Test fun reimportingFrostReplacesVersionTwoConversionAndKeepsSelection() {
        val dir = kotlin.io.path.createTempDirectory("frost-reimport").toFile()
        try {
            val store = CellDictionaryStore(dir)
            val entry = store.installFile(frost.byteInputStream())
            val ids = setOf(entry.id)
            store.select(entry.id, true)
            store.markApplied(ids)
            val file = store.dictionaryFile(entry.id)
            val expected = file.readText()
            assertTrue(expected.contains("行长\thang zhang\t1248\n"))
            file.writeText(expected.replace("\t1248\n", "\t100\n"))
            val old = store.read().copy(installed = listOf(entry.copy(weightFormat = 2)))
            File(dir, "state.json").writeText(Json.encodeToString(CellDictionaryState.serializer(), old))
            assertEquals(entry.id, store.installFile(frost.byteInputStream()).id)
            assertEquals(expected, file.readText())
            assertEquals(ids, store.read().selected)
            assertTrue(store.read().pending)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `common line layouts`() {
        assertEquals("你好|ni hao", code("你好 ni hao"))
        assertEquals("你好|ni hao", code("你好\tni hao\t100"))      // Rime
        assertEquals("你好|ni hao", code("'ni'hao 你好"))            // Sogou export
        assertEquals("你好|ni hao", code("ni'hao 你好 1"))           // QQ export
        assertEquals("你好|ni hao", code("nihao,你好"))
        assertEquals("西安|xi an", code("西安 xian"))                // run together, split by character count
        assertEquals("策略|ce lve", code("策略 ce lue"))
        assertEquals("你好|ni hao", code("你好\tni'hao'\t1"))           // Baidu
        assertEquals("你好|ni hao", code("你好(ni|hao) 20000"))         // Baidu mobile
        assertEquals("你好|ni hao", code("nihao\t你好\tzh-CN"))         // Gboard dictionary.txt
        assertEquals("你好|ni hao", code("ni hao \t你好\tc=3 d=0.9 t=12"))  // Rime user dictionary snapshot
    }

    @Test
    fun `lines without usable pinyin are skipped`() {
        assertNull(code("你好"))
        assertNull(code("你好 hello"))
        assertNull(code("你 ni"))  // single characters are not imported, as with SCEL
    }

    @Test
    fun `stroke dictionary lines are kept for stroke input instead of skipped`() {
        assertEquals("猫娘", TxtCellDictionary.strokeWord("猫娘 pz"))
        assertEquals("猫娘", TxtCellDictionary.strokeWord("猫娘\tpzpshhsszhsh'zphnzhhzpn\t100"))
        assertEquals("骆驼", TxtCellDictionary.strokeWord("zzhpzns 骆驼"))
        assertNull(TxtCellDictionary.strokeWord("你好 hello"))
        assertNull(TxtCellDictionary.strokeWord("你好"))
        assertNull(TxtCellDictionary.strokeWord("你 p"))
        val words = ArrayList<String>()
        val text = "猫娘 pz\n你好 ni hao\n骆驼 zz\n猫娘 pzps'zphn\n你好 hello\n"
        val summary = TxtCellDictionary.read({ text.byteInputStream() }, { words += it }) { }
        assertEquals(listOf("猫娘", "骆驼"), words)
        assertEquals(1, summary.count)
        assertEquals(2, summary.stroke)
        assertEquals(1, summary.skipped)
        // 只有笔画编码的文件也能导入，不再报「没有读到带拼音的词条」。
        assertEquals(1, TxtCellDictionary.read({ "猫娘 pz\n".byteInputStream() }) { }.stroke)
    }

    @Test
    fun `encodings and rime header`() {
        val text = "# comment\n---\nname: x\n...\n你好\tni hao\n世界\tshi jie\n"
        val parsed = TxtCellDictionary.parse(text.toByteArray(Charsets.UTF_8))
        assertEquals(listOf("你好", "世界"), parsed.entries.map { it.word })
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "你好 nihao\r\n".toByteArray(Charsets.UTF_16LE)
        assertEquals("ni hao", TxtCellDictionary.parse(utf16).entries.single().code)
        val gbk = "你好 ni hao\n".toByteArray(charset("GB18030"))
        assertEquals("你好", TxtCellDictionary.parse(gbk).entries.single().word)
    }

    @Test
    fun `english lines of a mixed list are kept as written`() {
        val text = "敌法师 di fa shi\nAme\nTeam Spirit\tteamspirit\t100\n33\nx\n"
        val parsed = TxtCellDictionary.parse(text.toByteArray(Charsets.UTF_8))
        assertEquals(listOf("敌法师"), parsed.entries.map { it.word })
        assertEquals(listOf("Ame", "Team Spirit"), parsed.english)
        assertEquals(2, parsed.skipped)  // a bare number and one letter are no words
        assertEquals(listOf("Ame"), TxtCellDictionary.parse("Ame\n".toByteArray()).english)
    }

    @Test
    fun `a count column after english words is not part of the word`() {
        // 12-19 群友截图：词库每行「词 权重」，英文补全出 life 0、light 0。
        val counted = "life 0\nlight 0\nlike 0\nlinux 0\nLinux\nLinkerd\nlist 12\nlittle 0\n你好 ni hao 0\n"
        assertEquals(listOf("life", "light", "like", "linux", "Linux", "Linkerd", "list", "little"),
            TxtCellDictionary.parse(counted.toByteArray()).english)
        // 数字是词的一部分的少数几行照旧（内置 Dota 2 词库的 Pos 1、RTX 4090）。
        val names = "Ame\nTopson\nPos 1\nRTX 4090\nLlama 3\nTeam Spirit\nGitHub\nWeChat\n"
        assertEquals(listOf("Ame", "Topson", "Pos 1", "RTX 4090", "Llama 3", "Team Spirit", "GitHub", "WeChat"),
            TxtCellDictionary.parse(names.toByteArray()).english)
        // tab 分列的行，tab 前的数字是词自己的。
        val tabbed = (1..6).joinToString("") { "Pos $it\tpos$it\t100\n" }
        assertEquals((1..6).map { "Pos $it" }, TxtCellDictionary.parse(tabbed.toByteArray()).english)
        // 已经连词频存下的英文词，读出时去掉。
        assertEquals(listOf("life", "light", "like", "line", "Linux"),
            TxtCellDictionary.withoutCountColumn(listOf("life 0", "light 0", "like 0", "line 0", "Linux", "light 3")))
    }

    @Test
    fun `english words with a Sogou spelled code keep only the word`() {
        // #560：深蓝词库转出来的英文行，编码是一个个字母（'a'b'o'u't），不能和词连成一个词。
        val text = "'a'b'o'u't about\nhello 'h'e'l'l'o\n'n'e'w'y'o'r'k New York\nabout\t'a'b'o'u't\t100\n'x'y'z about\n"
        val parsed = TxtCellDictionary.parse(text.toByteArray(Charsets.UTF_8))
        assertEquals(listOf("about", "hello", "New York"), parsed.english)
        assertEquals(1, parsed.skipped)  // code and word differ: left as it was, and a leading ' is no word
        assertEquals("Team Spirit", TxtCellDictionary.withoutSpelledCode("Team Spirit"))
    }

    @Test
    fun `tone marks as in wanxiang`() {
        assertEquals("阿爸|a ba", code("阿爸\tā bà\t716"))
        assertEquals("绿色|lv se", code("绿色\tlǜ sè\t100"))
        assertEquals("女儿|nv er", code("女儿\tnǚ ér\t100"))
        assertEquals("略微|lve wei", code("略微\tlüè wēi\t100"))
        assertEquals("你好|ni hao", code("你好 nǐhǎo"))
    }

    @Test
    fun `duplicates are dropped in file order without a map of all words`() {
        val text = "---\nname: x\n...\n你好\tnǐ hǎo\t9\n世界\tshì jiè\t8\n你好\tni hao\t1\n你好\tnǐ hāo\t1\n"
        val words = mutableListOf<String>()
        val summary = TxtCellDictionary.read({ text.byteInputStream() }) { words += it.word + "|" + it.code }
        assertEquals(listOf("你好|ni hao", "世界|shi jie"), words)
        assertEquals(2, summary.count)
        assertEquals(0, summary.skipped)
    }

    @Test
    fun `key set keeps every distinct key across growth`() {
        val set = TxtCellDictionary.LongSet()
        for (i in 0L until 100_000L) assertTrue(set.add(i * 0x9E3779B97F4A7C15uL.toLong()))
        for (i in 0L until 100_000L) assertFalse(set.add(i * 0x9E3779B97F4A7C15uL.toLong()))
        assertEquals(100_000, set.size)
    }

    /** #1247：Unicode 易经卦符（U+4DC0–U+4DFF）与多音节拼音词条应正确识别为词库词条。 */
    @Test
    fun `yijing hexagram symbols with space-separated pinyin are imported`() {
        val text = "䷀\tqian wei tian\n䷁\tkun wei di\n䷿\thuo shui wei ji\n"
        val parsed = TxtCellDictionary.parse(text.toByteArray(Charsets.UTF_8))
        assertEquals(listOf("䷀", "䷁", "䷿"), parsed.entries.map { it.word })
        assertEquals(listOf("qian wei tian", "kun wei di", "huo shui wei ji"), parsed.entries.map { it.code })
        assertEquals(0, parsed.skipped)
        // 无效编码或纯 ASCII 不得误收为符号词条
        assertNull(TxtCellDictionary.parseLine("䷀\tnot_a_syllable_xyz"))
        assertNull(TxtCellDictionary.parseLine("abc\tqian wei tian"))
        // 混着汉字的不当符号词：读音和字数对不上
        assertNull(TxtCellDictionary.parseLine("张三★ zhang"))
        assertNull(TxtCellDictionary.parseLine("笑😀\txiao"))
    }

    @Test
    fun `rime userdb imports directly, skips deleted entries, keeps English word case and mixed words`() {
        val userdb = """
            # Rime user dictionary
            #@/db_name	rime_ice
            #@/db_type	userdb
            #@/rime_version	1.14.0
            #@/tick	571786
            #@/user_id	lixinoffice
            I盘	i pan 	c=0 d=0 t=571718
            U盘	u pan 	c=0 d=0 t=571718
            U盾	u dun 	c=0 d=0 t=571718
            ni hao 	你好	c=3 d=0.9 t=571718
            shan chu 	删除	c=-1 d=0.1 t=571718
            iphone 	iPhone	c=5 d=0.9 t=571718
            GitHub	github 	c=2 d=0.5 t=571718
            b zhan 	B站	c=4 d=0.8 t=571718
            U盘 100
        """.trimIndent() + "\n"
        val entries = mutableListOf<DictEntry>()
        val mixed = mutableListOf<DictEntry>()
        val summary = TxtCellDictionary.read({ userdb.byteInputStream() }, mixed = { mixed += it }) { entries += it }
        assertEquals(listOf("你好|ni hao"), entries.map { "${it.word}|${it.code}" })
        assertEquals(listOf("I盘|ipan", "U盘|upan", "U盾|udun", "B站|bzhan"), mixed.map { "${it.word}|${it.code}" })
        assertEquals(listOf("iPhone", "GitHub"), summary.english)
        assertEquals(4, summary.mixed)
        // c=-1 被静默跳过，不计入失败行；只有没有编码的「U盘 100」计入 skipped。
        assertEquals(1, summary.skipped)

        // 仅含中英混合词的 userdb 片段也能正常解析，不再报「没有读到词条」。
        val mixedOnly = "# Rime user dictionary\nI盘\ti pan \tc=0 d=0 t=571718\nU盘\tu pan \tc=0 d=0 t=571718\n"
        val parsed = TxtCellDictionary.parse(mixedOnly.toByteArray())
        assertEquals(listOf("I盘|ipan", "U盘|upan"), parsed.mixed.map { "${it.word}|${it.code}" })
        assertNull(TxtCellDictionary.mixedEntry("你好\thello"))
        assertNull(TxtCellDictionary.mixedEntry("U盘 100"))
    }
}
