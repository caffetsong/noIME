package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.service.ZhuyinKeys
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.InputLayout
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LayoutKind

/** Visual cap geometry, sharing the renderer's gutters and adaptive gaps. */
internal data class KeyboardSquareSnap(
    val columns: Float,
    val split: Boolean,
    val keypad: Boolean,
    /** 分体中缝占整张键盘宽度的比例。 */
    val gapFraction: Float = 0.1f,
    /** 「加宽按键」：与渲染同一套留白和键缝（分体不加宽）。 */
    val wideKeys: Boolean = false,
    /** 键盘体分几排高（普通字母键盘 4 排，ClearFlow/蜂窝/注音 5 排，开了「数字行」再加 [NUMBER_ROW_HEIGHT_WEIGHT]），方形按主按键算。 */
    val rows: Float = 4f,
    /** 「候选字大小」超过 22sp 时候选栏放大的倍数（[candidateTextZoom]）；候选栏变高，按键区相应变矮。 */
    val candidateZoom: Float = 1f,
    /** 主按键占用的网格列份数（默认 1 格；14 键等合并键大于 1）。间距策略仍按 [columns] 算，实际键格宽 = cellWidthDp * keySpan。 */
    val keySpan: Float = 1f,
    /** 键盘体垂直留白（dp，多数键盘 8dp；假名九键底部无额外 8dp 边距为 0dp）。 */
    val verticalInsetDp: Float = 8f,
    /** 蜂窝六边形布局：保留上下突出留白并按正六边形比例（宽 = 高 × √3/2）吸附。 */
    val honeycomb: Boolean = false,
    /** 设计主题的视觉键缝横向/纵向缩放（与 [scaledKeyVisualPadding] 一致，普通主题为 1f）。 */
    val gapScaleX: Float = 1f,
    val gapScaleY: Float = 1f,
) {
    val section get() = if (keypad) "t9" else "qwerty"

    fun capDifference(rect: ResizeRect, density: Float, extra: Float,
        floating: Boolean, spacing: Pair<Float?, Float?>): Float {
        val width = rect.width / density
        val panelHeight = (rect.height - extra) / density
        val bodyHeight = panelHeight - candidateBarHeightDp(candidateBarScale(width, panelHeight) * candidateZoom)
        val fraction = if (split) SplitKeyboardGeometry.keyWidthFraction(width, gapFraction,
            SplitKeyboardGeometry.gutterDp(floating)) else 1f
        val widened = wideKeys && !split
        val policy = (if (keypad) KeyVisualPolicy.T9 else KeyVisualPolicy.Qwerty)
            .withSpacing(KeySpacings.current)
            .let { if (widened) it.widened() else it }
            .copy(maxKeyWidth = Float.MAX_VALUE)
        val metrics = keyboardGridMetrics(policy, width, bodyHeight, columns, rows = rows,
            horizontalInsetDp = if (widened) KeyVisualPolicy.WideKeysGutter else 8f,
            verticalInsetDp = verticalInsetDp,
            allowShrink = floating, widthFraction = fraction, growthSpacing = spacing)
        fun scaledGap(baseGap: Float, scale: Float, cellDp: Float, capFraction: Float): Float {
            if (scale == 1f) return baseGap
            val baseInset = baseGap / 2f
            val capInset = if (cellDp > 0f) cellDp * capFraction else 16f
            return 2f * minOf(baseInset * scale, maxOf(baseInset, capInset))
        }
        val gapX = scaledGap(resolvedVisualGap(spacing.first, metrics.insetX ?: 0f), gapScaleX, metrics.cellWidthDp, 0.13f)
        val gapY = scaledGap(resolvedVisualGap(spacing.second, metrics.insetY ?: 0f) + 2f * metrics.extraInsetY,
            gapScaleY, metrics.cellHeightDp, 0.15f)
        val capWidth = metrics.cellWidthDp * keySpan - gapX
        val targetHeight = if (honeycomb) {
            // 蜂窝上下各留 (bodyHeight - 8)/32 突出空间，六边形帽高为内缩格高的 4/3；正六边形满足 宽 = 高 × √3/2。
            val rowCell = metrics.cellHeightDp * (15f / 16f)
            val hexHeight = (rowCell - gapY) * (4f / 3f)
            hexHeight * (kotlin.math.sqrt(3f) / 2f)
        } else {
            metrics.cellHeightDp - gapY
        }
        return capWidth - targetHeight
    }

    /**
     * 当前宽度下按键恰好为正方形时的面板总高度（px，含 [extra]）；
     * 范围内没有方形点时返回 null。
     */
    fun squareTotalHeightPx(rect: ResizeRect, density: Float, extra: Float, floating: Boolean,
        spacing: Pair<Float?, Float?>, minTotalDp: Float = 100f, maxTotalDp: Float = 800f): Float? {
        fun diff(totalDp: Float) = capDifference(
            ResizeRect(rect.left, rect.bottom - totalDp * density, rect.right, rect.bottom),
            density, extra, floating, spacing)
        var low = minTotalDp
        var high = maxTotalDp
        // 面板越高按键越高：差值随高度单调下降；两端同号说明范围内没有方形点。
        if (diff(low) < 0f || diff(high) > 0f) return null
        repeat(24) {
            val mid = (low + high) / 2f
            if (diff(mid) > 0f) low = mid else high = mid
        }
        return (low + high) / 2f * density
    }

    companion object {
        private const val T9_GRID_COLUMNS = 5f * 3f / 3.4f

        private fun keypadSnap(
            columns: Float,
            wideKeys: Boolean,
            verticalInsetDp: Float,
            candidateZoom: Float,
            gapScaleX: Float,
            gapScaleY: Float,
        ) = KeyboardSquareSnap(
            columns = columns,
            split = false,
            keypad = true,
            wideKeys = wideKeys,
            candidateZoom = candidateZoom,
            verticalInsetDp = verticalInsetDp,
            gapScaleX = gapScaleX,
            gapScaleY = gapScaleY,
        )

        private fun letterGridSnap(
            zhuyin: Boolean,
            split: Boolean,
            gapFraction: Float,
            wideKeys: Boolean,
            numberRow: Boolean,
            numberRowFullHeight: Boolean,
            keyRows: List<List<String>>,
            fourteenKey: Boolean,
            customLayout: CustomKeyboardLayout?,
            evenMerged: Boolean,
            candidateZoom: Float,
            gapScaleX: Float,
            gapScaleY: Float,
        ): KeyboardSquareSnap {
            val columns = if (keyRows.isNotEmpty()) letterKeyboardColumns(keyRows, fourteenKey)
                else if (zhuyin) 11f else 10f
            val bodyRows = if (keyRows.isNotEmpty()) letterKeyboardBodyRows(keyRows)
                else if (zhuyin) 5f else 4f
            val extraNumberRow = if (numberRowShown(numberRow, zhuyin)) numberRowHeightWeight(numberRowFullHeight) else 0f
            val keySpan = if (keyRows.isNotEmpty()) letterKeyboardRepresentativeSpan(
                keyRows, columns, fourteenKey, customLayout, evenMerged)
                else if (fourteenKey) 2f else 1f
            return KeyboardSquareSnap(
                columns = columns,
                split = split,
                keypad = false,
                gapFraction = gapFraction,
                wideKeys = wideKeys,
                rows = bodyRows + extraNumberRow,
                candidateZoom = candidateZoom,
                keySpan = keySpan,
                honeycomb = isHoneycomb(keyRows),
                gapScaleX = gapScaleX,
                gapScaleY = gapScaleY,
            )
        }

        fun forLayout(
            kind: LayoutKind,
            split: Boolean,
            gapFraction: Float = 0.1f,
            wideKeys: Boolean = false,
            numberRow: Boolean = false,
            numberRowFullHeight: Boolean = false,
            keyRows: List<List<String>> = emptyList(),
            fourteenKey: Boolean = false,
            customLayout: CustomKeyboardLayout? = null,
            evenMerged: Boolean = false,
            candidateZoom: Float = 1f,
            gapScaleX: Float = 1f,
            gapScaleY: Float = 1f,
        ): KeyboardSquareSnap? = when (kind) {
            LayoutKind.ALPHABETIC, LayoutKind.MERGED -> letterGridSnap(
                zhuyin = false, split = split, gapFraction = gapFraction, wideKeys = wideKeys,
                numberRow = numberRow, numberRowFullHeight = numberRowFullHeight,
                keyRows = keyRows, fourteenKey = fourteenKey, customLayout = customLayout,
                evenMerged = evenMerged, candidateZoom = candidateZoom,
                gapScaleX = gapScaleX, gapScaleY = gapScaleY,
            )
            LayoutKind.ZHUYIN -> letterGridSnap(
                zhuyin = true, split = false, gapFraction = gapFraction, wideKeys = wideKeys,
                numberRow = false, numberRowFullHeight = false,
                keyRows = keyRows, fourteenKey = false, customLayout = null,
                evenMerged = false, candidateZoom = candidateZoom,
                gapScaleX = gapScaleX, gapScaleY = gapScaleY,
            )
            LayoutKind.T9, LayoutKind.STROKE_KEYPAD, LayoutKind.NUMBER -> keypadSnap(
                columns = T9_GRID_COLUMNS, wideKeys = wideKeys, verticalInsetDp = 8f,
                candidateZoom = candidateZoom, gapScaleX = gapScaleX, gapScaleY = gapScaleY,
            )
            LayoutKind.KANA_KEYPAD -> keypadSnap(
                columns = 5f, wideKeys = wideKeys, verticalInsetDp = 0f,
                candidateZoom = candidateZoom, gapScaleX = gapScaleX, gapScaleY = gapScaleY,
            )
            LayoutKind.HANDWRITING -> null
        }

        /** 按当前屏幕上实际渲染的键盘与按键行构造正方形吸附几何。 */
        fun forActiveKeyboard(
            profile: InputProfile,
            schemaId: String,
            isAsciiMode: Boolean,
            keyboardState: KeyboardLayoutState,
            split: Boolean,
            gapFraction: Float,
            preferences: KeyboardInputPreferences,
            candidateZoom: Float = 1f,
            gapScaleX: Float = 1f,
            gapScaleY: Float = 1f,
        ): KeyboardSquareSnap? = when (keyboardState) {
            is KeyboardLayoutState.Number -> if (!isAsciiMode && profile.layout.kind == LayoutKind.KANA_KEYPAD) {
                keypadSnap(5f, preferences.wideKeys, 0f, candidateZoom, gapScaleX, gapScaleY)
            } else {
                keypadSnap(T9_GRID_COLUMNS, preferences.wideKeys, 8f, candidateZoom, gapScaleX, gapScaleY)
            }
            is KeyboardLayoutState.Stroke ->
                keypadSnap(T9_GRID_COLUMNS, preferences.wideKeys, 8f, candidateZoom, gapScaleX, gapScaleY)
            else -> {
                val customLayout = KeysConfigHelper.letterLayout(schemaId, isAsciiMode)
                val fourteenKey = !isAsciiMode && profile.layout == InputLayout.MERGED14
                val zhuyinAligned = !isAsciiMode && profile.layout.kind == LayoutKind.ZHUYIN && preferences.zhuyinAligned
                val rows = (customLayout?.typingRows() ?: KeysConfigHelper.getKeyRows(schemaId, isAsciiMode))
                    .let { if (zhuyinAligned) ZhuyinKeys.alignedRows(it) else it }
                forLayout(
                    kind = profile.layout.kind,
                    split = split,
                    gapFraction = gapFraction,
                    wideKeys = preferences.wideKeys,
                    numberRow = preferences.numberRow,
                    numberRowFullHeight = preferences.numberRowFullHeight,
                    keyRows = rows,
                    fourteenKey = fourteenKey,
                    customLayout = customLayout,
                    evenMerged = preferences.evenMergedKeys && !split,
                    candidateZoom = candidateZoom,
                    gapScaleX = gapScaleX,
                    gapScaleY = gapScaleY,
                )
            }
        }
    }
}

/** Only snap the dragged edge, within six dp; leaving that band releases immediately. */
internal fun ResizeRect.snapSquareKeys(handle: ResizeHandle, geometry: KeyboardSquareSnap?,
    bounds: ResizeRect, density: Float, extra: Float, floating: Boolean,
    spacing: Pair<Float?, Float?>, thresholdDp: Float = 6f): ResizeRect {
    if (geometry == null || handle == ResizeHandle.NONE) return this
    // Reaching the window boundary wins over the optional square detent.
    // Otherwise a square point six dp short of the edge could prevent full width again.
    val atWidthBoundary = when (handle) {
        ResizeHandle.LEFT, ResizeHandle.TOP_LEFT, ResizeHandle.BOTTOM_LEFT -> left <= bounds.left + 0.5f * density
        ResizeHandle.RIGHT, ResizeHandle.TOP_RIGHT, ResizeHandle.BOTTOM_RIGHT -> right >= bounds.right - 0.5f * density
        else -> false
    }
    if (atWidthBoundary) return this
    val horizontal = handle in listOf(ResizeHandle.LEFT, ResizeHandle.RIGHT,
        ResizeHandle.TOP_LEFT, ResizeHandle.TOP_RIGHT, ResizeHandle.BOTTOM_LEFT, ResizeHandle.BOTTOM_RIGHT)
    fun shifted(delta: Float): ResizeRect = when (handle) {
        ResizeHandle.LEFT, ResizeHandle.TOP_LEFT, ResizeHandle.BOTTOM_LEFT -> copy(left = left + delta)
        ResizeHandle.RIGHT, ResizeHandle.TOP_RIGHT, ResizeHandle.BOTTOM_RIGHT -> copy(right = right + delta)
        ResizeHandle.TOP -> copy(top = top + delta)
        ResizeHandle.BOTTOM -> copy(bottom = bottom + delta)
        else -> this
    }
    val tolerance = thresholdDp * density
    var low = -tolerance
    var high = tolerance
    fun error(delta: Float) = geometry.capDifference(shifted(delta), density, extra, floating, spacing)
    val increasing = (horizontal && handle in listOf(ResizeHandle.RIGHT, ResizeHandle.TOP_RIGHT,
        ResizeHandle.BOTTOM_RIGHT)) || handle == ResizeHandle.TOP
    if (error(low) * error(high) > 0f) return this
    repeat(20) {
        val mid = (low + high) / 2f
        if ((error(mid) < 0f) == increasing) low = mid else high = mid
    }
    val snapped = shifted((low + high) / 2f)
    return if (snapped.left >= bounds.left && snapped.right <= bounds.right &&
        snapped.top >= bounds.top && snapped.bottom <= bounds.bottom &&
        snapped.width > 0f && snapped.height > 0f) snapped else this
}
