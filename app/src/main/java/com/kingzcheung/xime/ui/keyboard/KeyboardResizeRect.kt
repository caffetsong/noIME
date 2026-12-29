package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.roundToInt

/**
 * 键盘调节的几何模型：**以矩形的四条边为唯一状态**。
 *
 * 之前用「宽度/高度 + 中心偏移」作主状态，拖左边就变成"改宽度"，于是左右两边一起动、
 * 看起来像整体缩放，边框也永远贴不到真实卡片边界。现在拖动只移动被拖的那条边：
 * 拖左边时右边必须不动，拖上边时下边必须不动，角上同时移动两条边。
 *
 * 坐标系：覆盖层（KeyboardView 内容区）本地坐标，原点在左上。
 */
internal data class ResizeRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun translated(dx: Float, dy: Float): ResizeRect =
        ResizeRect(left + dx, top + dy, right + dx, bottom + dy)
}


internal fun ResizeRect.toRect(): Rect = Rect(Offset(left, top), Offset(right, bottom))

internal fun Rect.toResizeRect(): ResizeRect = ResizeRect(left, top, right, bottom)


/** 把矩形完整收进给定边界；仅用于进入调节/窗口尺寸变化时消除历史越界状态。 */
internal fun ResizeRect.coerceInside(bounds: ResizeRect): ResizeRect {
    val w = width.coerceAtMost(bounds.width).coerceAtLeast(1f)
    val h = height.coerceAtMost(bounds.height).coerceAtLeast(1f)
    val newLeft = left.coerceIn(bounds.left, (bounds.right - w).coerceAtLeast(bounds.left))
    val newTop = top.coerceIn(bounds.top, (bounds.bottom - h).coerceAtLeast(bounds.top))
    return ResizeRect(newLeft, newTop, newLeft + w, newTop + h)
}

/** Keep the unsnapped position so small drag events can accumulate and leave the center magnet. */
internal class FixedKeyboardMoveGesture(
    initial: ResizeRect,
    private val bounds: ResizeRect,
    snapDistancePx: Float,
) {
    private var raw = initial.coerceInside(bounds)
    // Even a nearly full-width keyboard must still be movable all the way to either edge.
    private val snapDistance = snapDistancePx.coerceIn(0f, (bounds.width - raw.width).coerceAtLeast(0f) / 4f)

    /** 上一次移动是否被居中或左右贴边吸住（用于吸附振动）。 */
    var snapped = false
        private set

    fun move(dx: Float): ResizeRect {
        raw = raw.translated(dx, 0f).coerceInside(bounds)
        val toCenter = bounds.centerX - raw.centerX
        if (kotlin.math.abs(toCenter) <= snapDistance) {
            snapped = kotlin.math.abs(toCenter) > 0.01f
            return raw.translated(toCenter, 0f)
        }
        val canDockEdge = bounds.width - raw.width >= ONE_HANDED_MIN_SIDE_RAIL_DP / 2f
        if (canDockEdge) {
            val toLeft = bounds.left - raw.left
            if (kotlin.math.abs(toLeft) <= snapDistance) {
                snapped = kotlin.math.abs(toLeft) > 0.01f
                return raw.translated(toLeft, 0f)
            }
            val toRight = bounds.right - raw.right
            if (kotlin.math.abs(toRight) <= snapDistance) {
                snapped = kotlin.math.abs(toRight) > 0.01f
                return raw.translated(toRight, 0f)
            }
        }
        snapped = false
        return raw
    }
}

/** Only snap the edge being resized; callers keep their unsnapped drag accumulator. */
internal fun ResizeRect.snapFixedEdgeToCenter(
    handle: ResizeHandle, bounds: ResizeRect, minWidth: Float, snapDistance: Float,
): ResizeRect {
    val center = bounds.centerX
    val distance = snapDistance.coerceAtLeast(0f)
    return when (handle) {
        ResizeHandle.LEFT, ResizeHandle.TOP_LEFT, ResizeHandle.BOTTOM_LEFT ->
            if (kotlin.math.abs(left - center) <= distance && right - center >= minWidth)
                copy(left = center) else this
        ResizeHandle.RIGHT, ResizeHandle.TOP_RIGHT, ResizeHandle.BOTTOM_RIGHT ->
            if (kotlin.math.abs(right - center) <= distance && center - left >= minWidth)
                copy(right = center) else this
        else -> this
    }
}

/**
 * 拖动手柄的结果矩形。固定对边，只移动被拖的边（角同时移动两条边）。
 *
 * [bounds] 是可拖范围（覆盖层尺寸），[minWidth]/[minHeight] 是尺寸下限；
 * 夹紧只作用在被拖的边上，所以对边坐标严格不变。
 */
internal fun ResizeRect.dragBy(
    handle: ResizeHandle,
    dx: Float,
    dy: Float,
    bounds: ResizeRect,
    minWidth: Float,
    minHeight: Float,
    maxWidth: Float = bounds.width,
    maxHeight: Float = bounds.height,
): ResizeRect {
    val minW = minWidth.coerceAtMost(bounds.width).coerceAtLeast(1f)
    val minH = minHeight.coerceAtMost(bounds.height).coerceAtLeast(1f)
    val maxW = maxWidth.coerceIn(minW, bounds.width)
    val maxH = maxHeight.coerceIn(minH, bounds.height)
    var left = left
    var top = top
    var right = right
    var bottom = bottom

    val leftMin = { kotlin.math.max(bounds.left, right - maxW) }
    val rightMax = { kotlin.math.min(bounds.right, left + maxW) }
    val topMin = { kotlin.math.max(bounds.top, bottom - maxH) }
    val bottomMax = { kotlin.math.min(bounds.bottom, top + maxH) }
    // 矩形有一部分在 [bounds] 外（窗口或边衬区变了、存的尺寸低于今天的下限）时，
    // 「留够最小尺寸」和「不出边界」可能同时做不到，范围上限小于下限，coerceIn 会抛异常闪退
    // （11-03 SM-S9180 1.15.51：maximum 1876.0 is less than minimum 1977.1982）。这时边界优先：边停在边界上。
    fun Float.towardLow(low: Float, high: Float) = if (high < low) low else coerceIn(low, high)
    fun Float.towardHigh(low: Float, high: Float) = if (high < low) high else coerceIn(low, high)

    when (handle) {
        ResizeHandle.LEFT -> left = (left + dx).towardLow(leftMin(), right - minW)
        ResizeHandle.RIGHT -> right = (right + dx).towardHigh(left + minW, rightMax())
        ResizeHandle.TOP -> top = (top + dy).towardLow(topMin(), bottom - minH)
        ResizeHandle.BOTTOM -> bottom = (bottom + dy).towardHigh(top + minH, bottomMax())
        ResizeHandle.TOP_LEFT -> {
            left = (left + dx).towardLow(leftMin(), right - minW)
            top = (top + dy).towardLow(topMin(), bottom - minH)
        }
        ResizeHandle.TOP_RIGHT -> {
            right = (right + dx).towardHigh(left + minW, rightMax())
            top = (top + dy).towardLow(topMin(), bottom - minH)
        }
        ResizeHandle.BOTTOM_LEFT -> {
            left = (left + dx).towardLow(leftMin(), right - minW)
            bottom = (bottom + dy).towardHigh(top + minH, bottomMax())
        }
        ResizeHandle.BOTTOM_RIGHT -> {
            right = (right + dx).towardHigh(left + minW, rightMax())
            bottom = (bottom + dy).towardHigh(top + minH, bottomMax())
        }
        // 中间留白：整体平移，宽高不变（悬浮键盘用来移动位置）。
        ResizeHandle.NONE -> {
            val w = width.coerceAtMost(bounds.width)
            val h = height.coerceAtMost(bounds.height)
            left = (left + dx).coerceIn(bounds.left, (bounds.right - w).coerceAtLeast(bounds.left))
            top = (top + dy).coerceIn(bounds.top, (bounds.bottom - h).coerceAtLeast(bounds.top))
            right = left + w
            bottom = top + h
        }
    }
    return ResizeRect(left, top, right, bottom)
}

/** 手柄命中所在的边/角；[ResizeHandle.NONE] 表示不是手柄（悬浮键盘上用于移动位置）。 */
internal enum class ResizeHandle {
    NONE, TOP, BOTTOM, LEFT, RIGHT, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
}

internal const val RESIZE_EDGE_HIT_DP = 26f
/** 左右边把手从系统返回手势里排除的竖向长度；系统每条边最多认 200dp。 */
internal const val RESIZE_EDGE_GESTURE_EXCLUSION_DP = 200f
internal const val RESIZE_CORNER_HIT_DP = 36f

/** 固定键盘底边把手离系统底部手势区上沿至少留这么高（dp）。 */
internal const val BOTTOM_HANDLE_GESTURE_CLEARANCE_DP = 12f

/**
 * 固定键盘底边（底部留白）把手的 y，和 [frame] 同一坐标。
 * 手势导航时键盘底边贴着或落进系统底部手势区，按住把手往上拖会被系统当成回桌面（10-31 vivo 用户反馈）；
 * 这时把手抬到手势区上沿之上 [clearancePx]，限制在卡片内。[gestureZoneTopPx] 为 null
 * （三键导航、读不到）或底边离手势区够远时就在底边，和原来一样。
 */
internal fun fixedBottomHandleY(frame: ResizeRect, gestureZoneTopPx: Float?, clearancePx: Float): Float {
    val safe = (gestureZoneTopPx ?: return frame.bottom) - clearancePx
    if (frame.bottom <= safe) return frame.bottom
    return safe.coerceIn(frame.top, frame.bottom)
}

/**
 * 调节框样式（dp），照用户给的设计图：一圈细线像选框一样框住键盘，四角是 L 形括号，
 * 四边中点是短条，括号和短条都骑在线上，外沿与键盘外沿齐平。
 */
internal data class ResizeFrameStyle(
    val strokeDp: Float,
    /** 四边短条粗细。 */
    val handleThicknessDp: Float,
    /** 四边短条长度。 */
    val handleLengthDp: Float,
    /** 四角括号线宽。 */
    val bracketThicknessDp: Float,
    /** 四角括号两条臂的长度。 */
    val cornerLegDp: Float,
)

/**
 * 按实际键盘的宽度和高度取比例（400dp 为 1 倍，上限 2 倍），小悬浮窗和矮横屏用较细的框。
 * 短条和括号放大 [RESIZE_HANDLE_ACTIVE_SCALE] 倍仍在
 * [RESIZE_EDGE_HIT_DP] 边带内；括号两臂落在 [RESIZE_CORNER_HIT_DP] 角区附近。
 */
internal fun resizeFrameStyle(frameSpanDp: Int): ResizeFrameStyle {
    val scale = (frameSpanDp / 400f).coerceIn(0.85f, 2f)
    return ResizeFrameStyle(
        strokeDp = 2f * scale,
        handleThicknessDp = 5f * scale,
        handleLengthDp = 36f * scale,
        bracketThicknessDp = 4f * scale,
        cornerLegDp = 20f * scale,
    )
}

/** 拖动中的把手放大倍数。 */
internal const val RESIZE_HANDLE_ACTIVE_SCALE = 1.25f

/**
 * 手柄命中：只认正在绘制的那一个矩形（[frame]）的边带，
 * 所以「看得见的边框」就是「拖得动的边框」，不存在两套坐标。
 *
 * 固定和悬浮都支持左右及角手柄；固定底边保留底部留白语义。
 */
internal fun resizeHandleAt(
    frame: ResizeRect, point: Offset, hitPx: Float, floating: Boolean,
    cornerHitPx: Float = hitPx,
    /** 固定键盘底边把手的 y；抬离系统手势区时（[fixedBottomHandleY]）从把手往上 [hitPx] 起就算底边。 */
    bottomHandleY: Float = frame.bottom,
): ResizeHandle {
    // Corners take priority over sides and movement. Cap inward reach on tiny windows
    // so the four targets cannot swallow the middle of an edge or the whole card.
    val corner = cornerHitPx.coerceAtLeast(hitPx)
        .coerceAtMost(minOf(frame.width, frame.height) / 3f)
    val nearLeft = kotlin.math.abs(point.x - frame.left) <= corner
    val nearRight = kotlin.math.abs(point.x - frame.right) <= corner
    val nearTop = kotlin.math.abs(point.y - frame.top) <= corner
    val nearBottom = kotlin.math.abs(point.y - frame.bottom) <= corner
    when {
        nearLeft && nearTop -> return ResizeHandle.TOP_LEFT
        nearRight && nearTop -> return ResizeHandle.TOP_RIGHT
        nearLeft && nearBottom -> return ResizeHandle.BOTTOM_LEFT
        nearRight && nearBottom -> return ResizeHandle.BOTTOM_RIGHT
    }
    if (point.x < frame.left - hitPx || point.x > frame.right + hitPx) return ResizeHandle.NONE
    if (point.y < frame.top - hitPx || point.y > frame.bottom + hitPx) return ResizeHandle.NONE
    val top = point.y < frame.top + hitPx
    val bottom = point.y > minOf(frame.bottom, bottomHandleY) - hitPx
    val left = point.x < frame.left + hitPx
    val right = point.x > frame.right - hitPx
    return when {
        top && left -> ResizeHandle.TOP_LEFT
        top && right -> ResizeHandle.TOP_RIGHT
        top -> ResizeHandle.TOP
        bottom && left -> ResizeHandle.BOTTOM_LEFT
        bottom && right -> ResizeHandle.BOTTOM_RIGHT
        // 底部中央移动，底部两角仍沿对角线调整大小。
        floating && bottom -> ResizeHandle.NONE
        left -> ResizeHandle.LEFT
        right -> ResizeHandle.RIGHT
        bottom -> ResizeHandle.BOTTOM
        else -> ResizeHandle.NONE
    }
}

/** 一个角的示意圆弧：[topLeft] 是外接方框左上角，[startAngle] 为 Compose 弧度起点。 */
internal data class ResizeCornerArc(val topLeft: Offset, val startAngle: Float)

/** 四角示意：与卡片圆角同圆心、同半径的 90° 圆弧（旧实现画直角 L，与圆角不同形）。 */
internal fun resizeCornerArcs(frame: ResizeRect, radiusPx: Float): List<ResizeCornerArc> {
    val diameter = radiusPx * 2f
    return listOf(
        ResizeCornerArc(Offset(frame.left, frame.top), 180f),
        ResizeCornerArc(Offset(frame.right - diameter, frame.top), 270f),
        ResizeCornerArc(Offset(frame.left, frame.bottom - diameter), 90f),
        ResizeCornerArc(Offset(frame.right - diameter, frame.bottom - diameter), 0f),
    )
}

/**
 * 矩形 → 服务状态（悬浮卡片）。
 *
 * 卡片按「底部居中 + 水平偏移」渲染，所以：
 * - horizontalOffsetDp = 矩形中心相对视图中心的位移；
 * - bottomOffsetDp = 矩形底边距视图底边的距离；
 * - heightDp 只算键盘内容高度，卡片总高还含 [dragBarHeightPx] 的拖条
 *   （与 FloatingKeyboardContainer 的 cardTotalHeight 一致）。
 */
internal data class ResizeGeometry(
    val widthDp: Int,
    val heightDp: Int,
    val horizontalOffsetDp: Int,
    val bottomOffsetDp: Int,
)

internal fun ResizeRect.toGeometry(
    viewWidthPx: Float,
    viewHeightPx: Float,
    dragBarHeightPx: Float,
    density: Float,
): ResizeGeometry = ResizeGeometry(
    widthDp = (width / density).roundToInt(),
    heightDp = ((height - dragBarHeightPx) / density).roundToInt(),
    horizontalOffsetDp = ((centerX - viewWidthPx / 2f) / density).roundToInt(),
    bottomOffsetDp = ((viewHeightPx - bottom) / density).roundToInt(),
)

/**
 * 服务状态 → 矩形（[toGeometry] 的逆）：用来验证「按状态渲染出来的卡片」和「调节框」
 * 是同一个矩形。
 */
internal fun geometryToResizeRect(
    widthDp: Int,
    heightDp: Int,
    horizontalOffsetDp: Int,
    bottomOffsetDp: Int,
    viewWidthPx: Float,
    viewHeightPx: Float,
    dragBarHeightPx: Float,
    density: Float,
): ResizeRect {
    val width = widthDp * density
    val height = heightDp * density + dragBarHeightPx
    val centerX = viewWidthPx / 2f + horizontalOffsetDp * density
    val bottom = viewHeightPx - bottomOffsetDp * density
    return ResizeRect(centerX - width / 2f, bottom - height, centerX + width / 2f, bottom)
}

/** 覆盖层尺寸矩形（可拖范围）。 */
internal fun viewRectOf(widthPx: Float, heightPx: Float): ResizeRect =
    ResizeRect(0f, 0f, widthPx.coerceAtLeast(1f), heightPx.coerceAtLeast(1f))
