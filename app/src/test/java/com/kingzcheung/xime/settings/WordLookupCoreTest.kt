package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WordLookupCoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun keyboardButtonsCarryOnlyTheKeyboardName() {
        assertEquals("26键", WordLookupCore.keyboardLabel(InputScheme.PINYIN, InputLayout.QWERTY))
        assertEquals("14键", WordLookupCore.keyboardLabel(InputScheme.PINYIN, InputLayout.MERGED14))
        assertEquals("九键", WordLookupCore.keyboardLabel(InputScheme.PINYIN, InputLayout.T9))
        assertEquals("双拼", WordLookupCore.keyboardLabel(InputScheme.DOUBLE_PINYIN, InputLayout.QWERTY))
        assertEquals("双拼14键", WordLookupCore.keyboardLabel(InputScheme.DOUBLE_PINYIN, InputLayout.MERGED14))
        assertNull(WordLookupCore.keyboardLabel(InputScheme.WUBI, InputLayout.QWERTY))
        assertNull(WordLookupCore.keyboardLabel(InputScheme.STROKE, InputLayout.STROKE))
    }

    @Test
    fun eachKeyboardGetsTheKeysItActuallySends() {
        assertEquals("ceshi", WordLookupCore.typedCode("ce shi", null, null, null))
        assertEquals("23744", WordLookupCore.typedCode("ce shi", PersonalDictManager.PhraseKeys.T9, null, null))
        assertEquals("CEAGU", WordLookupCore.typedCode("ce shi", PersonalDictManager.PhraseKeys.MERGED14, null, null))
        assertEquals("XYZ", WordLookupCore.typedCode("ce shi", null, null) { "XYZ" })
        assertNull(WordLookupCore.typedCode("", null, null, null))
        assertNull(WordLookupCore.typedCode("ㄘㄜ", null, null, null))
    }

    @Test
    fun readsColumnsAndKeepsTheHeaviestReadingFirst() {
        val base = File(folder.root, "base.dict.yaml").apply {
            writeText("---\nname: base\n...\n测试\tce shi\t286644\n侧视\tce shi\t917\n行\txing\t9\n行\thang\t30\n")
        }
        // 腾讯词表只有 text、weight 两列：第二列不能当读音。
        val tencent = File(folder.root, "tencent.dict.yaml").apply {
            writeText("---\nname: tencent\ncolumns:\n  - text\n  - weight\n...\n测试\t5\n核桃\t148881\n")
        }
        val found = DictionaryLookup.scan(listOf(base, tencent), setOf("测试", "行", "核桃", "没有"))
        assertEquals(listOf("ce shi"), found["测试"]?.codes)
        assertEquals(286644L, found["测试"]?.weight)
        assertEquals(listOf("hang", "xing"), found["行"]?.codes)
        assertEquals(emptyList<String>(), found["核桃"]?.codes)
        assertEquals(148881L, found["核桃"]?.weight)
        assertNull(found["没有"])
    }

    @Test
    fun anUnlistedWordIsReadPieceByPiece() {
        val tables = mapOf(
            "核桃" to DictionaryLookup.TableEntry(listOf("he tao"), 148881),
            "峪" to DictionaryLookup.TableEntry(listOf("yu"), 10),
        )
        assertEquals("he tao yu" to true, WordLookupCore.reading("核桃峪", tables))
        assertEquals("he tao" to false, WordLookupCore.reading("核桃", tables))
        assertEquals("" to true, WordLookupCore.reading("核桃仁", tables))
    }

    @Test
    fun candidatesKeepEngineOrderAndShowWhereEachComesFrom() {
        val rows = listOf(
            arrayOf("侧视", "", "phrase"), arrayOf("测试", "", "phrase"), arrayOf("测试", "", "sentence"),
            arrayOf("核桃峪", "", "user_phrase"), arrayOf("测", "", "phrase"),
        )
        val builtIn = mapOf("测试" to DictionaryLookup.TableEntry(listOf("ce shi"), 286644),
            "侧视" to DictionaryLookup.TableEntry(listOf("ce shi"), 917), "测" to DictionaryLookup.TableEntry(listOf("ce"), 50))
        val list = WordLookupCore.candidates(rows, "测试", builtIn, imported = setOf("测试"), phrases = emptySet(),
            pinned = setOf("侧视"), hidden = emptySet())
        assertEquals(listOf("侧视", "测试", "核桃峪", "测"), list.map { it.text })
        assertEquals(listOf(1, 2, 3, 4), list.map { it.rank })
        assertTrue(list[0].pinned && list[0].builtIn)
        assertEquals(286644L, list[1].weight)
        assertTrue(list[1].imported)
        assertTrue(list[2].learned && list[2].weight == null)
        assertTrue(list[3].single)
    }

    @Test
    fun aDeletedWordStaysOnTheListMarkedAndUnranked() {
        val rows = listOf(arrayOf("测试", "", "phrase"), arrayOf("侧视", "", "phrase"))
        val list = WordLookupCore.candidates(rows, "侧室", emptyMap(), emptySet(), emptySet(), emptySet(), hidden = setOf("侧室"))
        assertEquals("侧室", list.last().text)
        assertNull(list.last().rank)
        assertTrue(list.last().deleted)
        assertFalse(list.first().deleted)
    }

    @Test
    fun rankLineNamesEveryKeyboard() {
        val keyboards = listOf(LookupKeyboard("26键", "rime_ice", "ceshi"), LookupKeyboard("九键", "t9_pinyin", "23744"))
        fun row(text: String, rank: Int) = LookupCandidate(text, rank, null, false, false, false, false, false, false, false)
        val result = WordLookupResult("测试", "ce shi", false, emptyList(), null, false, false, false, keyboards,
            listOf(listOf(row("测试", 1)), listOf(row("侧视", 1), row("测试", 2))))
        assertEquals("26键 1 · 九键 2", result.ranks)
        val missing = result.copy(candidates = listOf(listOf(row("测试", 1)), listOf(row("侧视", 1))))
        assertEquals("26键 1 · 九键 —", missing.ranks)
    }

    @Test
    fun phrasePinyinLearnabilityAndNormalization() {
        assertTrue(WordLookupCore.isPinyinLearnablePhrase("张小明"))
        assertFalse(WordLookupCore.isPinyinLearnablePhrase("张"))
        assertFalse(WordLookupCore.isPinyinLearnablePhrase("a@b.com"))
        assertFalse(WordLookupCore.isPinyinLearnablePhrase("第一行\n第二行"))
        assertEquals("zhang xiao ming", WordLookupCore.normalizePinyinReading("zhang xiao ming", 3))
        assertEquals("zhang xiao ming", WordLookupCore.normalizePinyinReading("zhāng'xiǎo'míng", 3))
        assertEquals("zhang xiao ming", WordLookupCore.normalizePinyinReading("zhangxiaoming", 3))
        assertEquals("lv xing", WordLookupCore.normalizePinyinReading("lǚ xíng", 2))
        assertNull(WordLookupCore.normalizePinyinReading("zxm", 3))
        assertNull(WordLookupCore.normalizePinyinReading("zhang xiao", 3))
    }

    @Test
    fun readingFromRimeDirAutoAnnotatesNames() {
        File(folder.root, "rime_ice.dict.yaml").writeText(
            "---\nname: rime_ice\n...\n张\tzhang\t500\n小\txiao\t500\n明\tming\t500\n"
        )
        assertEquals("zhang xiao ming", WordLookupCore.readingFromRimeDir(folder.root, "张小明"))
    }

    @Test
    fun phraseOnlyWordIsMarkedNotInPinyinDict() {
        val result = WordLookupResult(
            word = "张小明",
            reading = "zhang xiao ming",
            readingGuessed = true,
            sources = listOf(LookupSource("我的短语", "zxm")),
            builtInWeight = null,
            inPhrases = true,
            learned = false,
            deleted = false,
            keyboards = emptyList(),
            candidates = emptyList(),
            inPinyinDict = false,
        )
        assertFalse(result.unlisted)
        assertFalse(result.inPinyinDict)
    }
}
