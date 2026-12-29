package com.kingzcheung.xime.settings

import com.kingzcheung.xime.settings.ScelDictionary.rimeLine
import org.junit.Assert.assertEquals
import org.junit.Test

/** #773：导入 Rime 词典（.dict.yaml）留它自己的权重列，不再全写成 100。 */
class RimeDictWeightTest {
    private fun read(text: String, annotator: TxtCellDictionary.Annotator? = null): List<String> {
        val out = ArrayList<String>()
        TxtCellDictionary.read({ text.byteInputStream() }, annotator = annotator) { out += "${it.word}|${it.code}|${it.weight}" }
        return out
    }

    /** 安装时写进词库包的行。 */
    private fun converted(text: String): String = buildString {
        TxtCellDictionary.read({ text.byteInputStream() }) { rimeLine(it) }
    }

    @Test fun rimeHeaderToleratesTrailingWhitespaceAndCommentsBetweenColumns() {
        val rows = "测试\tce shi\t5000\n低权\tdi quan\t3\n缺省\tque sheng\n"
        val expected = "测试\tce shi\t5000\n低权\tdi quan\t3\n缺省\tque sheng\t100\n"
        val header = "---\nname: test\nversion: \"1\"\n"
        assertEquals(expected, converted(header + "... \t \r\n" + rows))
        assertEquals(expected, converted(header +
            "columns:\n  - text\n  - code\n\n  # 列间的注释不是列表结尾\n  - weight\t# 词频\n...\n" + rows))
        assertEquals("测试\tce shi\t0\n低权\tdi quan\t100\n", converted(header +
            "columns:\n  - weight\n# 空行和注释也不改变列顺序\n\n  - text\n  - code\n...\n" +
            "0\t测试\tce shi\n-42\t低权\tdi quan\n"))
    }

    @Test fun withAWeightColumnEachWordKeepsItsOwnWeight() {
        // issue 里的例子：表头写了 columns: text, code, weight。
        val text = "---\nname: test\nversion: \"1\"\nsort: by_weight\ncolumns:\n  - text\n  - code\n  - weight\n...\n" +
            "测试\tce shi\t5000\n低权\tdi quan\t3\n小数\txiao shu\t0.6\n"
        assertEquals(listOf("测试|ce shi|5000", "低权|di quan|3", "小数|xiao shu|1"), read(text))
        assertEquals("测试\tce shi\t5000\n低权\tdi quan\t3\n小数\txiao shu\t1\n", converted(text))
        // 没写 columns: 的表头按 Rime 默认的 text、code、weight 读。
        assertEquals(listOf("测试|ce shi|5000"), read("---\nname: t\n...\n测试\tce shi\t5000\n"))
        // 万象写带声调的拼音。
        assertEquals(listOf("阿爸|a ba|716"), read("---\nname: t\n...\n阿爸\tā bà\t716\n"))
    }

    @Test fun withoutAWeightColumnWordsGet100() {
        val noColumn = "---\nname: t\ncolumns: [text, code]\n...\n测试\tce shi\n"
        assertEquals(listOf("测试|ce shi|100"), read(noColumn))
        // 有权重列、个别行没写或写成百分数：这几行是 100，别的行照写。
        val mixed = "---\nname: t\n...\n测试\tce shi\n低权\tdi quan\t3\n百分\tbai fen\t10%\n"
        assertEquals(listOf("测试|ce shi|100", "低权|di quan|3", "百分|bai fen|100"), read(mixed))
        // 不是 Rime 词典（没有表头）的词频列照旧不读：百度、QQ 的计数和 Rime 权重不是一个量级。
        assertEquals(listOf("你好|ni hao|100"), read("你好\tni'hao'\t20000\n"))
        assertEquals(listOf("你好|ni hao|100"), read("你好(ni|hao) 20000\n"))
    }

    @Test fun pinyinColumnIsReadByTheHeaderAndOtherColumnsStayOut() {
        // 列的顺序按表头：拼音在前也认；stem 列不混进拼音。
        val codeFirst = "---\nname: t\ncolumns:\n  - code\n  - text\n  - weight\n  - stem\n...\n" +
            "ce shi\t测试\t5000\tcs\n"
        assertEquals(listOf("测试|ce shi|5000"), read(codeFirst))
        val stem = "---\nname: t\ncolumns: [text, code, weight, stem]\n...\n测试\tce shi\t5000\tcs\n"
        assertEquals(listOf("测试|ce shi|5000"), read(stem))
        // 没有拼音列（columns: text, weight）：按内置词库注音，权重照文件。
        val annotator = TxtCellDictionary.Annotator { wanted ->
            mapOf("测试" to "ce shi", "低" to "di", "权" to "quan").filterKeys { it in wanted }
        }
        val noCode = "---\nname: t\ncolumns:\n  - text\n  - weight\n...\n测试\t5000\n低权\t3\n"
        assertEquals(listOf("测试|ce shi|5000", "低权|di quan|3"), read(noCode, annotator))
    }

    @Test fun explicitlyWeightedSingleCharactersInRimeYamlAreKeptWhileUnweightedKnownSinglesAreSkipped() {
        val annotator = TxtCellDictionary.Annotator { wanted ->
            mapOf("宾" to "bin", "彬" to "bin").filterKeys { it in wanted }
        }
        val yaml = "---\nname: t\ncolumns: [text, code, weight]\n...\n宾\tbin\t200000\n彬\tbin\n沢\tze\n"
        assertEquals(listOf("宾|bin|200000", "沢|ze|100"), read(yaml, annotator))
        assertEquals(listOf("宾|bin|200000"), read(yaml))
    }
}
