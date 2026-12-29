package com.kingzcheung.xime.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户 11-16：中文页要有间隔号；中、英两页能对应的符号放在同一格，常用的在前。 */
class SymbolPanelPairingTest {
    private fun page(id: String) = SymbolData.categories.first { it.id == id }.symbols
    private val zh = page("punctuationSymbols")
    private val en = page("englishSymbols")
    private val math = page("mathematicalSymbols")

    @Test fun chinesePageHasTheInterpunctAndEllipsisNearTheFront() {
        assertTrue(zh.indexOf("·") in 0 until 20)
        assertTrue(zh.indexOf("…") in 0 until 20)
    }

    @Test fun sameCellHoldsTheChineseAndEnglishFormOfOneSymbol() {
        val pairs = listOf("，" to ",", "。" to ".", "？" to "?", "！" to "!", "：" to ":", "；" to ";",
            "、" to "\\", "“" to "\"", "‘" to "'", "（" to "(", "）" to ")", "…" to "…", "—" to "-",
            "～" to "~", "·" to "·", "《" to "<", "》" to ">", "【" to "[", "】" to "]", "／" to "/",
            "＠" to "@", "＃" to "#", "￥" to "$", "％" to "%", "＆" to "&", "＊" to "*", "＿" to "_",
            "＝" to "=", "＋" to "+", "｜" to "|", "｀" to "`", "｛" to "{", "｝" to "}")
        for ((c, e) in pairs) assertEquals("$c / $e", zh.indexOf(c), en.indexOf(e))
        // 最常用的句读排在最前面，两页一样。
        assertEquals(listOf("，", "。", "？", "！"), zh.take(4))
        assertEquals(listOf(",", ".", "?", "!"), en.take(4))
    }

    @Test fun pagesHaveNoDuplicateKeys() {
        assertEquals(zh.size, zh.distinct().size)
        assertEquals(en.size, en.distinct().size)
        assertEquals(math.size, math.distinct().size)
    }

    /** #1275：「数」页只有全角的 ＜＞，英文键盘里点出来就是全角。有全角写法的运算符，半角的要在这一页、排在全角前面。 */
    @Test fun mathPageOffersHalfWidthBeforeFullWidth() {
        val full = math.filter { it.length == 1 && it[0] in '！'..'～' }
        assertTrue(full.containsAll(listOf("＋", "－", "＜", "＞")))
        for (symbol in full) {
            val half = (symbol[0].code - 0xFEE0).toChar().toString()
            assertTrue("$symbol 没有半角的 $half", half in math)
            assertTrue("$half 应在 $symbol 前面", math.indexOf(half) < math.indexOf(symbol))
        }
    }

    @Test fun noEarlierSymbolWasDropped() {
        val oldZh = listOf("。", "，", "、", "：", "；", "‘", "’", "“", "”", "〝", "〞", "﹕", "︰", "﹔", "﹖", "﹑",
            "？", "！", "～", "—", "｜", "‖", "＂", "〃", "｀", "﹫", "﹏", "﹋", "︴", "々", "﹟", "﹩", "﹠", "﹪",
            "﹡", "﹢", "﹦", "‐", "￣", "―", "﹨", "﹍", "﹎", "＿", "（", "）", "〈", "〉", "﹛", "﹜", "『", "』",
            "〖", "〗", "［", "］", "《", "》", "〔", "〕", "「", "」", "【", "】", "︵", "︷", "︿", "︹", "︽",
            "︶", "︸", "﹀", "︺", "︾", "﹂", "﹄", "︼", "﹁", "﹃", "︻", "▲", "●", "□")
        val oldEn = listOf(".", ",", ";", ":", "!", "?", "'", "\"", "@", "#", "$", "%", "^", "&", "*", "-",
            "_", "=", "+", "~", "`", "|", "\\", "/", "(", ")", "[", "]", "{", "}", "<", ">",
            "·", "•", "…", "′", "″", "‴", "°", "§", "¶", "¦", "¬", "†", "‡", "‰", "‱", "©",
            "®", "™", "№", "ª", "º", "ˆ", "ˇ", "¨", "¸", "´", "¯", "˜", "ˉ",
            "¡", "¿", "‹", "›", "⎡", "⎦", "⎣", "⎤")
        assertEquals(emptyList<String>(), oldZh.filterNot { it in zh })
        assertEquals(emptyList<String>(), oldEn.filterNot { it in en })
    }
}
