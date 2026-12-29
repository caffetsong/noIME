package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分体键盘 = 正常 26 键 + 每行中线处同宽的一条缝。
 * 每个键只出现一次，左右两半各自保持正常键盘的上下错位。
 */
class SplitKeyboardGeometryTest {
    private val top = "qwertyuiop".map { it.toString() }
    private val middle = "asdfghjkl".map { it.toString() }
    private val bottom = "zxcvbnm".map { it.toString() }

    @Test fun everyKeyAppearsOnceAndRowsSplitAtTheMidline() {
        for (stagger in listOf(0f, 0.5f, 1f)) {
            val g = LetterKeyboardFrame(listOf(10, 9, 7)).geometry(1f, stagger)
            val counts = listOf(
                SplitKeyboardGeometry.leftCount(top, 0f, false),
                SplitKeyboardGeometry.leftCount(middle, g.middleRowInsetDp, false),
                SplitKeyboardGeometry.leftCount(bottom, g.outerKeyWeight, false),
            )
            // qwert|yuiop, asdfg|hjkl, zxcv|bnm：没有重复的 g / v。
            assertEquals("stagger=$stagger", listOf(5, 5, 4), counts)
        }
    }

    /** 手机与直板平板竖屏分体均自动回退完整键盘；手机横屏、平板横屏及展开跨竖折痕的折叠屏照常分体（用户 12-07「竖屏禁用，除非折叠屏」与 12-10 平板竖屏纠偏）。 */
    @Test fun narrowScreensFallBackToTheFullKeyboard() {
        for (phonePortrait in listOf(320, 360, 393, 412, 480, 599))
            assertEquals("width=$phonePortrait", false,
                SplitKeyboardGeometry.fitsScreen(phonePortrait, 2 * phonePortrait, phonePortrait, null))
        // 手机横屏：较短边是高。
        for (wide in listOf(640, 732, 853, 915))
            assertEquals("phone landscape width=$wide", true, SplitKeyboardGeometry.fitsScreen(wide, 393, 393, null))
        // 直板平板：竖屏不分体（不显示分体边界），横屏照常分体。
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(800, 1280, 800, null))
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(934, 1493, 934, null))
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(600, 960, 600, null))
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(1280, 800, 800, null))
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(1493, 934, 934, null))
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(960, 600, 600, null))
    }

    /** 他 12-07：手机竖屏禁用分体，哪怕「显示大小」调到最小、竖屏宽也过了 600dp。 */
    @Test fun phonesHeldUprightNeverSplitEvenWhenTheScreenIsWide() {
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(610, 1300, 590, null))
        // 同一台手机横过来照旧分体。
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(1300, 590, 590, null))
    }

    /** 折叠屏：只有输入法窗口跨在竖折痕两边才算展开；外屏、翻盖内屏竖着都是手机竖屏。 */
    @Test fun foldablesSplitOnlyWhenTheWindowSpansAVerticalFold() {
        // Pixel Fold 内屏竖着（约 701×841dp），折痕在中间：分体。
        val innerFold = KeyboardFold(350f, 0f, 351f, 841f, 701f, 841f, vertical = true, halfOpened = false)
        assertEquals(true, SplitKeyboardGeometry.spansVerticalFold(innerFold))
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(701, 841, 701, innerFold))
        // 三星内屏把「显示大小」调大、较短边掉到 600 以下：仍然按折痕分体。
        val zoomed = KeyboardFold(290f, 0f, 290f, 700f, 580f, 700f, vertical = true, halfOpened = true)
        assertEquals(true, SplitKeyboardGeometry.fitsScreen(580, 700, 580, zoomed))
        // 合上用外屏（约 360×780dp）：系统不报折痕，按手机竖屏不分体。
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(360, 780, 360, null))
        // 翻盖机（Flip）内屏竖着：折痕是横的，不算跨竖折痕，手机竖屏不分体。
        val flip = KeyboardFold(0f, 370f, 412f, 371f, 412f, 740f, vertical = false, halfOpened = true)
        assertEquals(false, SplitKeyboardGeometry.spansVerticalFold(flip))
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(412, 740, 412, flip))
        // 折痕在窗口边上或偏到一边（三折叠只露一块、副屏）：不算跨折痕。
        val edge = KeyboardFold(0f, 0f, 0f, 841f, 412f, 841f, vertical = true, halfOpened = false)
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(412, 841, 412, edge))
        val offCenter = KeyboardFold(60f, 0f, 61f, 841f, 412f, 841f, vertical = true, halfOpened = false)
        assertEquals(false, SplitKeyboardGeometry.fitsScreen(412, 841, 412, offCenter))
    }

    @Test fun customTenKeyRowsUseTheSameRule() {
        val colemakMiddle = "arstdhneio".map { it.toString() }
        assertEquals(5, SplitKeyboardGeometry.leftCount(colemakMiddle, 0f, false))
        assertEquals(4, SplitKeyboardGeometry.leftCount("zxcvbkm".map { it.toString() }, 1.5f, false))
        // 合并键按实际占位计算；中心正好压在中线上的键归左半（与 g 留在左边同一规则）。
        assertEquals(3, SplitKeyboardGeometry.leftCount(listOf("qw", "er", "ty", "ui", "op"), 0f, true))
        assertEquals(2, SplitKeyboardGeometry.leftCount(listOf("qw", "er", "ty", "ui", "op"), 0.5f, true))
    }

    @Test fun customWidthsMoveTheSplitToTheActualFingerBoundary() {
        // 默认每键一格时 qwert|yuiop；q 调到 2.5 格后 r 的中心已越过中线，缝落在 r 之前。
        assertEquals(5, SplitKeyboardGeometry.leftCount(top, 0f, true, top.map { 1f }))
        val widths = top.map { if (it == "q") 2.5f else 1f }
        assertEquals(4, SplitKeyboardGeometry.leftCount(top, 0f, true, widths))
        // 没有宽度的行仍按字母数，传入的 null 不改原有结果。
        assertEquals(5, SplitKeyboardGeometry.leftCount(top, 0f, true, null))
    }

    @Test fun gapKeepsEachHalfIdenticalToTheNormalKeyboard() {
        val g = LetterKeyboardFrame(listOf(10, 9, 7)).geometry(1f, 1f)
        val gap = 3.2f
        fun centers(keys: List<String>, start: Float, split: Int) = keys.indices.map { i ->
            start + i + 0.5f + if (split in 0..i) gap else 0f
        }
        val rows = listOf(
            Triple(top, 0f, SplitKeyboardGeometry.leftCount(top, 0f, false)),
            Triple(middle, g.middleRowInsetDp, SplitKeyboardGeometry.leftCount(middle, g.middleRowInsetDp, false)),
            Triple(bottom, g.outerKeyWeight, SplitKeyboardGeometry.leftCount(bottom, g.outerKeyWeight, false)),
        )
        for ((keys, start, split) in rows) {
            val normal = centers(keys, start, -1)
            val shifted = centers(keys, start, split)
            keys.indices.forEach { i ->
                // 左半位置不变，右半整体右移同一条缝宽：行间错位与正常键盘完全相同。
                assertEquals(keys[i], if (i < split) 0f else gap, shifted[i] - normal[i], 0.0001f)
            }
        }
    }

    @Test fun bottomRowSplitsInsideTheSpaceKey() {
        val (left, right) = SplitKeyboardGeometry.spaceSplit(QwertyBottomRowWeights.Standard)
        assertEquals(1.6f, left, 0.0001f)
        assertEquals(2.3f, right, 0.0001f)
        val b = QwertyBottomRowWeights.Standard
        assertEquals(5f, b.mode * 2 + b.punctuation + left, 0.0001f)
    }

    @Test fun automaticGapRestoresTheCalibratedPitchWithinLimits() {
        // 平板横屏：两半各五个标定键距，其余留作中缝。
        val wide = SplitKeyboardGeometry.defaultGap(1493f, 8f, 98.4f)
        assertEquals((1493f - 16f - 984f) / 1493f, wide, 0.0001f)
        // 屏幕不够宽：只留最小的自动中缝。
        assertEquals(SplitKeyboardGeometry.AUTO_MIN_GAP_FRACTION, SplitKeyboardGeometry.defaultGap(934f, 8f, 98.4f), 0.0001f)
        assertEquals(SplitKeyboardGeometry.FALLBACK_GAP_FRACTION, SplitKeyboardGeometry.defaultGap(1493f, 8f, null), 0.0001f)
        // 保存值被夹到每半仍能放下最小键宽的范围内。
        val range = SplitKeyboardGeometry.gapRange(600f, 8f)
        assertTrue(range.endInclusive * 600f <= 600f - 16f - 10f * SplitKeyboardGeometry.MIN_UNIT_DP + 0.01f)
        assertEquals(range.endInclusive, SplitKeyboardGeometry.resolvedGap(0.9f, 600f, 8f, null), 0.0001f)
        assertEquals(wide, SplitKeyboardGeometry.resolvedGap(-1f, 1493f, 8f, 98.4f), 0.0001f)
    }

    @Test fun fourteenKeySplitBreaksOnlyThePairsAcrossTheMidline() {
        val phone = listOf(
            SplitKeyboardGeometry.splitStraddlingPairs(listOf("qw", "er", "ty", "ui", "op"), 0f),
            SplitKeyboardGeometry.splitStraddlingPairs(listOf("as", "df", "gh", "jk", "l"), 0.5f),
            SplitKeyboardGeometry.splitStraddlingPairs(listOf("zx", "cv", "bn", "m"), 1.5f))
        assertEquals(listOf("qw", "er", "t", "y", "ui", "op"), phone[0])
        assertEquals(listOf("as", "df", "g", "h", "jk", "l"), phone[1])
        assertEquals(listOf("zx", "c", "v", "bn", "m"), phone[2])
        // 拆开后左右手与 26 键一致：t、g、v 在左，y、h、b 在右。
        assertEquals(3, SplitKeyboardGeometry.leftCount(phone[0], 0f, true))
        assertEquals(3, SplitKeyboardGeometry.leftCount(phone[1], 0.5f, true))
        assertEquals(3, SplitKeyboardGeometry.leftCount(phone[2], 1.5f, true))
        // 实体键盘错位：bn 跨中线而 cv 不跨。
        assertEquals(listOf("zx", "cv", "b", "n", "m"),
            SplitKeyboardGeometry.splitStraddlingPairs(listOf("zx", "cv", "bn", "m"), 0.75f))
        // 正好落在中线两侧的键不拆。
        assertEquals(listOf("as", "df", "gh", "jk"),
            SplitKeyboardGeometry.splitStraddlingPairs(listOf("as", "df", "gh", "jk"), 1f))
    }

    @Test fun keyWidthFractionLeavesExactlyTheGap() {
        val width = 1000f
        val fraction = SplitKeyboardGeometry.keyWidthFraction(width, 0.3f, 8f)
        assertEquals(width - 16f - 300f, (width - 16f) * fraction, 0.01f)
    }

    /**
     * 按 [KeyboardRowWithConfig] 的排法算一行各键的左右边：首键带行首留白，末键带行尾留白，
     * 第 [split] 个键前插入缝。返回 (键, 左, 右) 与缝的左右边。
     */
    private fun layoutRow(keys: List<String>, start: Float, unit: Float, split: Int, gap: Float, end: Float):
        Pair<List<Triple<String, Float, Float>>, Pair<Float, Float>?> {
        var x = start
        var gapEdges: Pair<Float, Float>? = null
        val placed = keys.mapIndexed { i, key ->
            if (i == split) { gapEdges = x to x + gap; x += gap }
            Triple(key, x, (x + unit).also { x = it })
        }
        if (split == keys.size) gapEdges = x to x + gap
        return placed to gapEdges
    }

    /** 「右半边也放 G 键」（#1264）：左右外边距对称，h j k l 原位不动，补上的 G 对称探入中缝，总宽不变。 */
    @Test fun rightGLinesUpUnderYuiopAndKeepsTheGap() {
        val width = 600f
        for (stagger in listOf(0f, 0.5f, 1f)) {
            val g = LetterKeyboardFrame(listOf(10, 9, 7)).geometry(1f, stagger)
            val gap = 120f
            val unit = (width - gap) / 10f
            val start = g.middleRowInsetDp * unit
            val end = g.middleRowEndInsetDp * unit
            val split = SplitKeyboardGeometry.leftCount(middle, g.middleRowInsetDp, false)
            val row = SplitKeyboardGeometry.homeRowWithRightG(middle, split, true, gap, end, unit)
            assertEquals("asdfgghjkl".map { it.toString() }, row.keys)
            assertEquals(5, row.mirrorIndex)
            assertEquals(end, row.endInset, 0.0001f)
            assertEquals(gap - unit, row.gap, 0.0001f)
            val (plainKeys, plainGap) = layoutRow(middle, start, unit, split, gap, end)
            val (keys, rowGap) = layoutRow(row.keys, start, unit, split, row.gap, row.endInset)
            // 左半 a s d f g 位置不变。
            (0 until 5).forEach { i -> assertEquals(plainKeys[i], keys[i]) }
            // 右半 h j k l 保持原位（不向右平移），补上的 g 紧贴在 h 左侧。
            (5 until 9).forEach { i ->
                assertEquals("stagger=$stagger ${plainKeys[i].first}", plainKeys[i].second, keys[i + 1].second, 0.001f)
                assertEquals(plainKeys[i].third, keys[i + 1].third, 0.001f)
            }
            assertEquals(plainKeys[5].second - unit, keys[5].second, 0.001f)
            assertEquals(plainKeys[5].second, keys[5].third, 0.001f)
            assertEquals(width, keys.last().third + row.endInset, 0.001f)
            // 居中中排（stagger=0f，左右均为 0.5u 外边距）下左右两半完全镜像对称：外边距相等、中缝居中。
            if (stagger == 0f) {
                assertEquals(keys.first().second, width - keys.last().third, 0.001f)
                assertEquals(rowGap!!.first, width - rowGap.second, 0.001f)
            }
        }
    }

    /** 选项关着、不分体、14 键、十键中排、缝太窄：原样返回，键、缝宽、行尾留白一个都不变。 */
    @Test fun rightGLeavesEveryOtherRowUntouched() {
        fun plain(keys: List<String>, split: Int, enabled: Boolean, gap: Float = 120f, end: Float = 24f, unit: Float = 48f) {
            val row = SplitKeyboardGeometry.homeRowWithRightG(keys, split, enabled, gap, end, unit)
            assertEquals(SplitHomeRow(keys, -1, gap, end), row)
        }
        plain(middle, 5, enabled = false)
        // 不分体（splitAt = -1）：开关开着也不加。
        plain(middle, -1, enabled = true, gap = 0f)
        plain(listOf("as", "df", "g", "h", "jk", "l"), 3, enabled = true)
        plain("arstdhneio".map { it.toString() }, 5, enabled = true)
        plain("asdfghjkl;".map { it.toString() }, 5, enabled = true)
        plain("qwertyuiop".map { it.toString() }, 5, enabled = true)
        plain("zxcvbnm".map { it.toString() }, 4, enabled = true)
        // 缝本身放不下一个键：不挤。
        plain(middle, 5, enabled = true, gap = 20f, end = 24f, unit = 48f)
    }

    /** 「填满留空处」：两侧照常分开排布，但中缝不挖空、不让出触摸。 */
    @Test fun filledGapKeepsTheSplitLayoutButLeavesNoHole() {
        val gap = SplitKeyboardGap()
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 160f))
        gap.reportRow(1, androidx.compose.ui.geometry.Rect(380f, 160f, 620f, 220f))
        assertEquals(androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 300f), gap.hole(300f))
        gap.updateFilled(true)
        assertEquals(null, gap.hole(300f))
        assertEquals(400f to 600f, gap.gapX())
        gap.updateFilled(false)
        assertTrue(gap.hole(300f) != null)
    }

    @Test fun sharedFooterKeepsItsBackgroundAndTouchesWhileTheKeyGapStaysOpen() {
        val gap = SplitKeyboardGap()
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 160f))
        gap.reportRow(3, androidx.compose.ui.geometry.Rect(380f, 220f, 620f, 298f))
        var changes = 0
        gap.onChanged = { changes++ }
        gap.updateFooterHeight(44f)
        gap.updateFooterHeight(44f)
        val expected = androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 256f)
        assertEquals(expected, gap.hole(300f))
        assertEquals(expected, gap.touchHole(300f))
        assertEquals(1, changes)
        gap.updateFooterHeight(80f)
        assertEquals(220f, gap.touchHole(300f)!!.bottom, 0f)
        gap.updateFooterHeight(0f)
        assertEquals(300f, gap.touchHole(300f)!!.bottom, 0f)
        assertEquals(3, changes)
    }

    /** 外层要不要离屏图跟着「这一刻挖不挖缝」走：填满、被面板盖住、没有分体时都不挖。 */
    @Test fun cutsKeyboardOnlyWhileAHoleIsCut() {
        val gap = SplitKeyboardGap()
        assertEquals(false, gap.cutsKeyboard)
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 160f))
        assertEquals(true, gap.cutsKeyboard)
        assertEquals(gap.hole(300f) != null, gap.cutsKeyboard)
        gap.updateFilled(true)
        assertEquals(false, gap.cutsKeyboard)
        gap.updateFilled(false)
        gap.updateExposed(false)
        assertEquals(false, gap.cutsKeyboard)
        assertEquals(null, gap.hole(300f))
    }

    /** 长按候选的卡等要点的层开着：中缝照样画（hole 不变），但触摸不让给应用；层关掉恢复（12-01 平板横屏点不动）。 */
    @Test fun coveringLayerTakesBackGapTouchesOnly() {
        val gap = SplitKeyboardGap()
        var changes = 0
        gap.onChanged = { changes++ }
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(400f, 100f, 600f, 160f))
        val hole = gap.hole(300f)
        assertEquals(hole, gap.touchHole(300f))
        changes = 0
        gap.coverTouches()
        gap.coverTouches()
        assertEquals(null, gap.touchHole(300f))
        assertEquals(hole, gap.hole(300f))
        assertEquals(true, gap.cutsKeyboard)
        assertEquals(400f to 600f, gap.gapX())
        gap.releaseTouches()
        assertEquals(null, gap.touchHole(300f))
        gap.releaseTouches()
        assertEquals(hole, gap.touchHole(300f))
        gap.releaseTouches()
        assertEquals(hole, gap.touchHole(300f))
        assertEquals(4, changes)
    }

    /** 已存缝宽比吸合门槛还窄（0.05–0.08）：要再往里拖一段才合拢，不是一碰就合；宽缝照旧在 0.08 合拢。 */
    @Test fun narrowSavedGapNeedsInwardTravelBeforeJoining() {
        assertEquals(SplitKeyboardGeometry.JOIN_GAP_FRACTION, SplitKeyboardGeometry.joinAt(0.25f), 1e-6f)
        assertEquals(SplitKeyboardGeometry.JOIN_GAP_FRACTION, SplitKeyboardGeometry.joinAt(0.11f), 1e-6f)
        val start = SplitKeyboardGeometry.MIN_GAP_FRACTION + 0.01f
        assertTrue(SplitKeyboardGeometry.joinAt(start) < start - 0.02f)
    }

    /** 状态栏显隐使输入法窗口上沿/左沿伸缩而键盘未重排时，已测得的中缝各行、栏顶和外侧边同步平移（#1154）。 */
    @Test fun shiftWindowOriginMovesRowsBarAreaAndOuterTogether() {
        val gap = SplitKeyboardGap()
        val owner = Any()
        gap.reportBarTop(1371f)
        gap.reportAreaTop(1486f)
        gap.reportRow(0, androidx.compose.ui.geometry.Rect(1400f, 1486f, 1992f, 1680f))
        gap.updateOuter(owner, 60f to 3332f)
        gap.shiftWindowOrigin(-24f, -105f)
        assertEquals(androidx.compose.ui.geometry.Rect(1376f, 1266f, 1968f, 2253f), gap.hole(2253f))
        assertEquals(36f to 3308f, gap.outerX)
    }
}
