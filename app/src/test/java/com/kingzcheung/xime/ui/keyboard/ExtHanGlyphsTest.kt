package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 候选里手机字体缺字形的字才换补字字体或码位方框兜底（12-14：𰻝；12-26：拆字扩展区缺字空白）。 */
class ExtHanGlyphsTest {
    @Test fun ordinaryCandidatesSkipFontLookup() {
        assertFalse(ExtHanGlyphs.mayNeed("常常面"))
        assertFalse(ExtHanGlyphs.mayNeed("abc 你好"))
        assertTrue(ExtHanGlyphs.mayNeed("𰻝𰻝面")) // 𰻝𰻝面
        assertTrue(ExtHanGlyphs.mayNeed("鿶"))
        assertTrue(ExtHanGlyphs.mayNeed("㴺")) // 扩展 A 区
    }

    @Test fun onlyMissingGlyphsAreMarkedAndNeighboursMerge() {
        val biang = "𰻝" // 𰻝 U+30EDD
        var asked = 0
        val ranges = ExtHanGlyphs.missingRanges("$biang${biang}面") { asked++; it == 0x30EDD }
        assertEquals(listOf(0 until 4), ranges)
        assertEquals(2, asked)
        // 系统字体有的扩展区字（𬌗 在 Noto CJK 里）不换。
        assertEquals(emptyList<IntRange>(), ExtHanGlyphs.missingRanges("𬌗") { false })
        // 编号前缀（实体键盘候选「1 𰻝」）后面的下标要对。
        assertEquals(listOf(2 until 4), ExtHanGlyphs.missingRanges("1 $biang") { true })
    }

    @Test fun splitSeparatesBundledFontFromUnrenderablePlaceholders() {
        val biang = "𰻝" // U+30EDD，内置补字字体有
        val c1 = "𣶰"    // U+23DB0，内置补字字体没有
        val c2 = "𱩽"    // U+31A7D，内置补字字体没有
        val split = ExtHanGlyphs.splitMissing(
            text = "1 $biang$c1${c2}面",
            lacks = { true },
            hasBundled = { it == 0x30EDD },
        )
        assertEquals(listOf(2 until 4), split.bundledRanges)
        // 相邻两个缺字必须各自独立占位，不能合并成一个方框。
        assertEquals(listOf(4 until 6, 6 until 8), split.unrenderableRanges)
    }

    @Test fun applyMissingStylesPreservesTextAndExistingSpans() {
        val biang = "𰻝"
        val missing1 = "𣶰"
        val missing2 = "𱩽"
        val base = buildAnnotatedString {
            withStyle(SpanStyle(color = Color.Black)) {
                append("$biang$missing1$missing2")
            }
            withStyle(SpanStyle(color = Color.Gray)) {
                append(" shui")
            }
        }
        val styled = ExtHanGlyphs.applyMissingStyles(
            text = base,
            lacks = { it == 0x30EDD || it == 0x23DB0 || it == 0x31A7D },
            hasBundled = { it == 0x30EDD },
            bundledFont = { FontFamily.Monospace },
        )
        // 原文和 UTF-16 下标必须完全不变，点击仍提交原字、拖选偏移不错位。
        assertEquals(base.text, styled.text)
        assertTrue(ExtHanGlyphs.hasMissingPlaceholder(styled))
        val placeholders = ExtHanGlyphs.placeholdersFor(styled)
        assertEquals(2, placeholders.size)
        assertEquals(2, placeholders[0].start)
        assertEquals(4, placeholders[0].end)
        assertEquals(4, placeholders[1].start)
        assertEquals(6, placeholders[1].end)
        // 既有 SpanStyle 保留，且 𰻝 额外叠加了补字字体。
        assertTrue(styled.spanStyles.any { it.item.color == Color.Black && it.start == 0 && it.end == 6 })
        assertTrue(styled.spanStyles.any { it.item.fontFamily == FontFamily.Monospace && it.start == 0 && it.end == 2 })
    }

    @Test fun bundledFontLoadFailureFallsBackToPlaceholderBox() {
        val biang = AnnotatedString("𰻝")
        val styled = ExtHanGlyphs.applyMissingStyles(
            text = biang,
            lacks = { true },
            hasBundled = { true },
            bundledFont = { null },
        )
        assertTrue(ExtHanGlyphs.hasMissingPlaceholder(styled))
        assertEquals(1, ExtHanGlyphs.placeholdersFor(styled).size)
    }

    @Test fun inlineContentTagMatchesComposeFoundation() {
        val composeTag = buildAnnotatedString { appendInlineContent("id", "x") }
            .getStringAnnotations(0, 1)
            .single()
            .tag
        assertEquals(composeTag, ExtHanGlyphs.INLINE_CONTENT_TAG)
    }

    @Test fun missingHexLinesSplitCleanly() {
        assertEquals("9F" to "A6", ExtHanGlyphs.missingHexLines(0x9FA6))
        assertEquals("23D" to "B0", ExtHanGlyphs.missingHexLines(0x23DB0))
        assertEquals("31A" to "7D", ExtHanGlyphs.missingHexLines(0x31A7D))
        assertEquals("10F" to "FFF", ExtHanGlyphs.missingHexLines(0x10FFFF))
    }

    @Test fun parseTtfCmapReadsBundledHanExtFont() {
        val candidates = listOf(
            File("src/main/assets/${ExtHanGlyphs.FONT_ASSET}"),
            File("app/src/main/assets/${ExtHanGlyphs.FONT_ASSET}"),
        )
        val fontFile = candidates.firstOrNull { it.isFile }
            ?: error("Bundled font not found from ${File(".").absolutePath}")
        val cps = ExtHanGlyphs.parseTtfCmapCodePoints(fontFile.readBytes())
        assertTrue("Expected >200 glyphs in ${ExtHanGlyphs.FONT_ASSET}, got ${cps.size}", cps.size > 200)
        assertTrue("Expected 𰻝 (U+30EDD) in bundled font", 0x30EDD in cps)
        assertFalse("Did not expect 𣶰 (U+23DB0) in bundled font", 0x23DB0 in cps)
        assertFalse("Did not expect 𱩽 (U+31A7D) in bundled font", 0x31A7D in cps)
        assertFalse("Did not expect 𰜰 (U+30730) in bundled font", 0x30730 in cps)
    }
}
