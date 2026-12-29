package com.kingzcheung.xime.ui.menubar

import com.kingzcheung.xime.clipboard.CLIPBOARD_LIST_PREVIEW_CHOICES
import com.kingzcheung.xime.clipboard.clipboardAutoCardLines
import com.kingzcheung.xime.clipboard.clipboardAutoImageCount
import com.kingzcheung.xime.clipboard.clipboardListPreviewLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 12-07 & #940：平铺行数按面板大小和字号算；列表模式默认 1 行并支持 1/2/4/自动(8) 预览行数。 */
class ClipboardCardLinesTest {
    /** 常见手机记录区约 220dp，正好是原来默认的 4 行；字放大行数变少，卡片高度不变；列表默认 1 行且可配。 */
    @Test fun linesFollowTheRecordsAreaAndTheTextSize() {
        assertEquals(4, clipboardAutoCardLines(220f, 100, 1f, list = false))
        assertEquals(2, clipboardAutoCardLines(220f, 150, 1f, list = false))
        assertEquals(2, clipboardAutoCardLines(220f, 100, 1.6f, list = false))
        assertEquals(1, clipboardAutoCardLines(220f, 100, 1f, list = true))
        assertEquals(2, clipboardAutoCardLines(220f, 100, 1f, list = true, listPreviewLines = 2))
        assertEquals(4, clipboardAutoCardLines(220f, 100, 1f, list = true, listPreviewLines = 4))
        assertEquals(4, clipboardAutoCardLines(220f, 100, 1f, list = true, listPreviewLines = 8))
        assertEquals(7, clipboardAutoCardLines(360f, 100, 1f, list = true, listPreviewLines = 8))
        assertEquals(8, clipboardAutoCardLines(2000f, 100, 1f, list = true, listPreviewLines = 8))
        assertEquals(1, clipboardListPreviewLines(0))
        assertEquals(1, clipboardListPreviewLines(99))
        assertEquals(listOf(1, 2, 4, 8), CLIPBOARD_LIST_PREVIEW_CHOICES)
        // 再矮也至少 2 行（平铺）/ 1 行（列表），再高最多 8 行。
        assertEquals(2, clipboardAutoCardLines(60f, 100, 1f, list = false))
        assertEquals(1, clipboardAutoCardLines(60f, 100, 1f, list = true, listPreviewLines = 4))
        assertEquals(8, clipboardAutoCardLines(2000f, 100, 1f, list = false))
        // 一张卡最多占记录区一半。
        listOf(160f, 220f, 300f, 400f).forEach { area ->
            val lines = clipboardAutoCardLines(area, 100, 1f, list = false)
            assertTrue("$area → $lines", lines == 2 || lines * 23f + 16f <= area * .5f)
        }
    }

    /** 平铺时图片最多两行：手机两列 4 张（原来的默认），平板更多；列表一排左右滑放 8 张。 */
    @Test fun picturesInAllTakeAtMostTwoRows() {
        assertEquals(4, clipboardAutoImageCount(400f, list = false))
        assertEquals(8, clipboardAutoImageCount(700f, list = false))
        assertEquals(2, clipboardAutoImageCount(244f, list = false))
        assertEquals(8, clipboardAutoImageCount(400f, list = true))
    }

    /** #497：卡片字号几档，没存过、存了别的数照旧 100（和现在一样大）。 */
    @Test fun cardTextSizeDefaultsToTheCurrentSize() {
        assertEquals(listOf(100, 115, 130, 150), CLIPBOARD_CARD_TEXT_SIZE_CHOICES)
        assertEquals(100, clipboardCardTextPercent(100))
        assertEquals(150, clipboardCardTextPercent(150))
        assertEquals(100, clipboardCardTextPercent(0))
        assertEquals(100, clipboardCardTextPercent(120))
    }
}
