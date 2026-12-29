package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 折叠屏的折痕（铰链）在输入法窗口里的位置，单位 dp，原点是窗口左上角；没有折痕或读不到时 [KeyboardFoldState.fold] 为 null。
 * 由服务从 Jetpack WindowManager 的 FoldingFeature 换算（[com.kingzcheung.xime.service.KeyboardFoldWatcher]）。
 */
internal data class KeyboardFold(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** 输入法窗口宽、高（dp），和折痕同一坐标系。 */
    val windowWidth: Float,
    val windowHeight: Float,
    /** 折痕竖着：屏幕分成左右两块（书本式折叠屏内屏竖着拿）。 */
    val vertical: Boolean,
    /** 半折（帐篷、桌面姿态）；摊平是 false。 */
    val halfOpened: Boolean,
)

/** 当前折痕；Compose 里读会跟着姿态变化重组（打开、合上、半折）。 */
internal object KeyboardFoldState {
    var fold by mutableStateOf<KeyboardFold?>(null)
}

/**
 * 折叠屏上键盘怎么摆（12-04 他转来的三星内屏截图）：
 * - 竖折痕 + 分体：两半各自居中在折痕两边那半块屏，外侧留白，谁也不压折痕；
 * - 横折痕 + 半折（翻盖机立在桌上）：键盘铺满折痕以下的下半屏，应用在上半屏。
 * 尺寸都是 dp。
 */
internal object FoldKeyboardGeometry {
    /**
     * 自动缝宽时每半占较窄那块屏的比例：截图里三星每半 683px / 半屏 960px ≈ 0.71。
     * 比原来「两半贴边、缝 12%」的键窄一些，两边都有留白，拇指够得着外侧的键。
     */
    const val DEFAULT_HALF_PANEL_FRACTION = 0.72f

    /** 折痕离窗口中线超过这个比例（相对窗口宽或高）不当作折叠屏的两半（例如三折叠只露一块、副屏）。 */
    private const val MAX_FOLD_OFFCENTER = 0.2f

    /**
     * 分体键盘横跨竖折痕时，折痕左右两块屏的宽（dp）：键盘区 [areaLeft]..[areaRight]（窗口坐标）。
     * 没有竖折痕、折痕不在键盘区中间附近、键盘没铺满窗口（悬浮、自由窗口）时为 null。
     */
    fun splitPanels(fold: KeyboardFold?, areaLeft: Float, areaRight: Float): Pair<Float, Float>? {
        if (fold == null || !fold.vertical) return null
        val width = areaRight - areaLeft
        if (!width.isFinite() || width <= 0f || fold.windowWidth <= 0f) return null
        // 只认铺满窗口的分体（固定键盘）：两边让开挖孔、导航栏的几十 dp 不算没铺满。
        if (width < fold.windowWidth * 0.85f) return null
        val middle = (fold.left + fold.right) / 2f
        if (kotlin.math.abs(middle - (areaLeft + areaRight) / 2f) > width * MAX_FOLD_OFFCENTER) return null
        val left = fold.left - areaLeft
        val right = areaRight - fold.right
        return if (left > 0f && right > 0f) left to right else null
    }

    /**
     * 两半居中在各自那块屏时，键盘区左右两侧要多留的白（dp）。每半键区宽 [halfWidth]，两半外侧原有 [gutter] 留边。
     * 某一边放不下（半边比那块屏还宽）时那边不留白；两边都不用留时返回 null（键盘照原样）。
     */
    fun centeredSides(panels: Pair<Float, Float>, halfWidth: Float, gutter: Float): Pair<Float, Float>? {
        if (!halfWidth.isFinite() || halfWidth <= 0f) return null
        val left = ((panels.first - halfWidth) / 2f - gutter).coerceAtLeast(0f)
        val right = ((panels.second - halfWidth) / 2f - gutter).coerceAtLeast(0f)
        return if (left < 0.5f && right < 0.5f) null else left to right
    }

    /** 分体每半键区宽（dp）：整宽 [width] 去掉两边留边和中缝（[gapFraction] × 宽）再对半。 */
    fun halfWidth(width: Float, gapFraction: Float, gutter: Float): Float =
        ((width - 2f * gutter - gapFraction * width) / 2f).coerceAtLeast(0f)

    /**
     * 两侧留白 [sides] 以后，中缝占变窄后键盘区的比例：每半键区宽和不留白时一样（键大小不变，只是挪到各自那块屏中间）。
     */
    fun gapAfterSides(width: Float, gapFraction: Float, gutter: Float, sides: Pair<Float, Float>): Float {
        val inner = width - sides.first - sides.second
        if (inner <= 0f) return gapFraction
        val gap = inner - 2f * gutter - 2f * halfWidth(width, gapFraction, gutter)
        return (gap / inner).coerceIn(0f, 1f)
    }

    /**
     * 折叠屏分体的自动缝宽（占整宽比例）：每半占较窄那块屏的 [DEFAULT_HALF_PANEL_FRACTION]。
     * 这里的「缝」和平常一样指两半之外的全部空余，居中后一部分变成外侧留白。
     */
    fun defaultGap(width: Float, gutter: Float, panels: Pair<Float, Float>): Float {
        val half = minOf(panels.first, panels.second) * DEFAULT_HALF_PANEL_FRACTION
        return ((width - 2f * gutter - 2f * half) / width).coerceAtLeast(0f)
    }

    /**
     * 半折立在桌上（横折痕、半折）时固定键盘卡片的高（dp）：折痕下沿到窗口底，去掉卡片下面的留白和导航条 [bottomSpace]。
     * 不是这种姿态、折痕不在屏幕中间附近、算出来太矮时为 null（照用户设的高度）。
     */
    fun tabletopKeyboardHeight(fold: KeyboardFold?, bottomSpace: Float): Int? {
        if (fold == null || fold.vertical || !fold.halfOpened || fold.windowHeight <= 0f) return null
        val middle = (fold.top + fold.bottom) / 2f
        if (kotlin.math.abs(middle - fold.windowHeight / 2f) > fold.windowHeight * MAX_FOLD_OFFCENTER) return null
        val height = fold.windowHeight - fold.bottom - bottomSpace.coerceAtLeast(0f)
        return height.toInt().takeIf { it >= 120 }
    }
}

/**
 * 分体两半在键盘区里怎么摆（dp）：[sides] 是两半外侧比平常的 8dp 留边多留的白，[gapFraction] 是中缝占去掉 [sides] 后那块的比例。
 * 26 键、14 键（KeyboardLayout）、九键（T9SplitKeyboard）和调节框（splitInnerEdgesEstimate）都按这一份排，不各算各的。
 *
 * 外侧边（12-07 群友：更新后宽屏横屏两边的留白怎么调都去不掉）：
 * - 用户在调节界面拖过外侧边（[outerDp] 不为 null，含 0）：两边按它对称留白，0 就是贴边，任何屏都一样；中缝宽度不变。
 * - 没拖过：平常贴边（和 1.15 一样）；折叠屏内屏两半居中在折痕两边（[FoldKeyboardGeometry]，12-04 的适配不变）。
 */
internal data class SplitPlacement(val sides: Pair<Float, Float>, val gapFraction: Float, val foldCentered: Boolean) {
    val hasSides: Boolean get() = sides.first >= 0.5f || sides.second >= 0.5f
    /** 去掉外侧留白后键盘区还有多宽。 */
    fun areaWidth(widthDp: Float): Float = (widthDp - sides.first - sides.second).coerceAtLeast(1f)

    /** 两半内侧边（从键盘左边量起，dp）。 */
    fun innerEdges(widthDp: Float, gutterDp: Float): Pair<Float, Float> {
        val area = areaWidth(widthDp)
        val half = ((area - 2f * gutterDp - gapFraction * area) / 2f).coerceAtLeast(0f)
        return (sides.first + gutterDp + half) to (widthDp - sides.second - gutterDp - half)
    }

    /** 两半外侧边（键区最外，不含 8dp 留边；从键盘左边量起，dp）。 */
    fun outerEdges(widthDp: Float): Pair<Float, Float> = sides.first to (widthDp - sides.second)

    companion object {
        /** 每半至少留这么多个最小键宽（[SplitKeyboardGeometry.MIN_UNIT_DP]），外侧边拖到这里停。 */
        private const val MIN_HALF_UNITS = 5f

        /** 外侧边最多往里拖多少（dp）：中缝不变，每半还剩 [MIN_HALF_UNITS] 个最小键宽。 */
        fun maxOuterDp(widthDp: Float, gapFraction: Float, gutterDp: Float): Float =
            (FoldKeyboardGeometry.halfWidth(widthDp, gapFraction, gutterDp) - MIN_HALF_UNITS * SplitKeyboardGeometry.MIN_UNIT_DP)
                .coerceAtLeast(0f)

        /**
         * [widthDp] 宽的键盘、整宽算的缝宽 [gapFraction]（[SplitKeyboardGeometry.resolvedGap]）、折痕两边那两块屏 [panels]
         * （不是折叠屏内屏为 null）、用户拖过的外侧边 [outerDp]（没拖过 null）。
         */
        fun resolve(widthDp: Float, gapFraction: Float, gutterDp: Float, panels: Pair<Float, Float>?, outerDp: Float?): SplitPlacement {
            val safeGap = if (gapFraction.isFinite()) gapFraction.coerceIn(0f, 1f) else 0f
            if (!widthDp.isFinite() || widthDp <= 0f) return SplitPlacement(0f to 0f, safeGap, false)
            if (outerDp != null && outerDp.isFinite()) {
                val outer = outerDp.coerceIn(0f, maxOuterDp(widthDp, safeGap, gutterDp))
                if (outer < 0.5f) return SplitPlacement(0f to 0f, safeGap, false)
                val area = widthDp - 2f * outer
                // 中缝的 dp 宽和没留白时一样，外侧往里拖只让两半变窄，内侧边不动。
                return SplitPlacement(outer to outer, if (area > 0f) (safeGap * widthDp / area).coerceIn(0f, 1f) else safeGap, false)
            }
            val sides = panels?.let { FoldKeyboardGeometry.centeredSides(it,
                FoldKeyboardGeometry.halfWidth(widthDp, safeGap, gutterDp), gutterDp) }
                ?: return SplitPlacement(0f to 0f, safeGap, false)
            return SplitPlacement(sides, FoldKeyboardGeometry.gapAfterSides(widthDp, safeGap, gutterDp, sides), true)
        }
    }
}

/**
 * 一次拖外侧边：[startDp] 起点留白，[maxDp] 最多拖到哪，吸附在贴边（0）和折叠屏自动居中的位置 [foldDp]。
 * 折叠屏自动居中改成手动时 [gapFraction] 是让中缝 dp 宽保持不变要写的缝宽（整宽比例），不用改时为 null。
 */
internal class SplitOuterDrag(val startDp: Float, val maxDp: Float, val foldDp: Float?, val gapFraction: Float?) {
    /** 往里拖了 [inwardDp]（向外为负）之后的留白，和吸到的点（给震动用，没吸到为 null）。 */
    fun after(inwardDp: Float, snapBandDp: Float): Pair<Float, String?> {
        val raw = (startDp + inwardDp).coerceIn(0f, maxDp)
        if (raw <= snapBandDp) return 0f to "split-outer-edge"
        if (foldDp != null && kotlin.math.abs(raw - foldDp) <= snapBandDp) return foldDp to "split-outer-fold"
        return raw to null
    }
}

/** 开始拖外侧边：从现在实际的留白起（没拖过时就是自动那份：平常 0，折叠屏居中的两边平均）。 */
internal fun splitOuterDragStart(widthDp: Float, gapFraction: Float, gutterDp: Float, outerDp: Float?,
    panels: Pair<Float, Float>? = SplitKeyboardGeometry.foldPanels(widthDp)): SplitOuterDrag {
    val auto = SplitPlacement.resolve(widthDp, gapFraction, gutterDp, panels, null)
    val foldDp = if (auto.foldCentered) (auto.sides.first + auto.sides.second) / 2f else null
    val current = if (outerDp != null) SplitPlacement.resolve(widthDp, gapFraction, gutterDp, panels, outerDp) else auto
    val start = (current.sides.first + current.sides.second) / 2f
    // 折叠屏自动居中时缝宽设置算的是「两半之外的全部空余」；改成手动外侧边后缝宽只管中缝，换算一次，中缝不跳。
    val gap = if (outerDp == null && auto.foldCentered) auto.gapFraction * auto.areaWidth(widthDp) / widthDp else null
    val maxDp = SplitPlacement.maxOuterDp(widthDp, gap ?: gapFraction, gutterDp)
    return SplitOuterDrag(start.coerceIn(0f, maxDp), maxDp, foldDp, gap)
}

/**
 * 分体九键（他 12-04：「九宫格的时候这个就作为分体键盘的样式」）两半的位置，dp，原点是键盘区左边：
 * 每半宽 [half]，左半从 [leftX]、右半从 [rightX] 开始，[middle] 是中缝（折叠屏上是折痕）正中，对调按钮放这里。
 */
internal data class T9SplitPlacement(val half: Float, val leftX: Float, val rightX: Float, val middle: Float) {
    companion object {
        /** 折叠屏内屏：两半一样大（较窄那块屏的 72%），各自居中在折痕两边那块屏。 */
        fun fold(width: Float, panels: Pair<Float, Float>): T9SplitPlacement {
            val (left, right) = panels
            val half = minOf(left, right) * FoldKeyboardGeometry.DEFAULT_HALF_PANEL_FRACTION
            return T9SplitPlacement(half, (left - half) / 2f, width - right + (right - half) / 2f,
                left + (width - left - right) / 2f)
        }

        /**
         * 其他够宽的屏（平板、手机横屏）：和 26 键分体一样两半贴着左右留边，中缝宽 [gapFraction] × 宽（同一个缝宽设置）；
         * 用户拖过外侧边时两边各多留 [outer]（dp，见 [SplitPlacement]），中缝不变。
         */
        fun edges(width: Float, gutter: Float, gapFraction: Float, outer: Float = 0f): T9SplitPlacement {
            if (!width.isFinite() || width <= 0f) return T9SplitPlacement(0f, 0f, 0f, 0f)
            val safeGap = if (gapFraction.isFinite()) gapFraction.coerceIn(0f, 1f) else 0f
            val safeGutter = if (gutter.isFinite()) gutter.coerceAtLeast(0f) else 0f
            val safeOuter = if (outer.isFinite()) outer else 0f
            val side = safeOuter.coerceIn(0f, SplitPlacement.maxOuterDp(width, safeGap, safeGutter))
            val half = (FoldKeyboardGeometry.halfWidth(width, safeGap, safeGutter) - side).coerceAtLeast(0f)
            return T9SplitPlacement(half, side + safeGutter, width - side - safeGutter - half, width / 2f)
        }
    }

    /**
     * 两半最外侧的边（dp，原点是键盘区左边），给候选栏／工具栏让开外侧留白用；两边都贴着键盘边时为 null。
     * [margin] 是两半离外侧边的留边（贴边排法是 gutter，折叠屏居中排法是 0）。
     */
    fun outerEdges(width: Float, margin: Float): Pair<Float, Float>? {
        val left = (leftX - margin).coerceAtLeast(0f)
        val right = (rightX + half + margin).coerceAtMost(width)
        return if (left >= 0.5f || width - right >= 0.5f) left to right else null
    }
}

/**
 * 分体两半外侧留白时，候选栏／工具栏那一行左右各让多少（px）：让到两半外侧边，栏边到第一个图标的距离和不留白时一样。
 * [outer] 是两半外侧边（窗口横坐标，[SplitKeyboardGap.outerX]），[barLeft]、[barWidth] 是整条栏在窗口里的位置和宽。
 * 12-08 平板验收截图：外侧边调过以后工具栏没缩，最左的菜单键落在留白上。
 */
internal fun splitBarOuterInsets(outer: Pair<Float, Float>?, barLeft: Float, barWidth: Float): Pair<Float, Float> {
    if (outer == null || barLeft.isNaN() || barWidth <= 0f) return 0f to 0f
    val half = barWidth / 2f
    return (outer.first - barLeft).coerceIn(0f, half) to (barLeft + barWidth - outer.second).coerceIn(0f, half)
}
