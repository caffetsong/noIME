package com.kingzcheung.xime.ui.keyboard

import android.graphics.Rect as AndroidRect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.twotone.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import kotlin.math.roundToInt

/** 单手键盘停靠到宿主窗口的哪一侧。 */
enum class OneHandedSide { LEFT, RIGHT }

/**
 * 固定键盘缩窄停靠到一侧时，另一侧空白区域的用途：
 * - [NONE]：全宽、居中、或空侧太窄放不下侧边按钮；
 * - [SIDE_CONTROLS]：空侧不够大到当宿主操作区，放置 Gboard 式竖排快捷按钮（换边、恢复全宽、调节尺寸）；
 * - [HOST_PASSTHROUGH]：空侧够宽（≥ [ONE_HANDED_HOST_ZONE_MIN_DP]），留给宿主应用点击和滚动，不放按钮栏。
 */
enum class OneHandedEmptySideMode { NONE, SIDE_CONTROLS, HOST_PASSTHROUGH }

internal const val ONE_HANDED_MIN_SIDE_RAIL_DP = 40f
internal const val ONE_HANDED_HOST_ZONE_MIN_DP = 200f
internal const val ONE_HANDED_DOCK_TOLERANCE_DP = 12f

internal data class OneHandedSideState(
    val mode: OneHandedEmptySideMode,
    val dockedSide: OneHandedSide?,
    val railLeftDp: Float,
    val railWidthDp: Float,
)

internal data class OneHandedTarget(
    val widthDp: Int,
    val offsetXDp: Int,
    val dockedSide: OneHandedSide,
    val mode: OneHandedEmptySideMode,
)

/**
 * 按当前固定键盘卡片与宿主的相对几何，判断空侧是否应显示单手按钮或作为宿主透传区。
 */
internal fun resolveOneHandedSideState(
    hostWidthDp: Float,
    cardLeftDp: Float,
    cardRightDp: Float,
    leftCutoutDp: Float = 0f,
    rightCutoutDp: Float = 0f,
    fold: KeyboardFold? = null,
): OneHandedSideState {
    if (!hostWidthDp.isFinite() || hostWidthDp <= 0f) {
        return OneHandedSideState(OneHandedEmptySideMode.NONE, null, 0f, 0f)
    }
    val leftEdge = leftCutoutDp.coerceAtLeast(0f)
    val rightEdge = rightCutoutDp.coerceAtLeast(0f)
    val leftSpace = (cardLeftDp - leftEdge).coerceAtLeast(0f)
    val rightSpace = (hostWidthDp - cardRightDp - rightEdge).coerceAtLeast(0f)

    if (rightSpace <= ONE_HANDED_DOCK_TOLERANCE_DP &&
        leftSpace >= ONE_HANDED_MIN_SIDE_RAIL_DP &&
        leftSpace > rightSpace + ONE_HANDED_DOCK_TOLERANCE_DP
    ) {
        val hingeSeparatesHost = fold != null && fold.vertical &&
            cardLeftDp >= fold.right - 4f &&
            (fold.left - leftEdge) >= ONE_HANDED_HOST_ZONE_MIN_DP
        val mode = if (hingeSeparatesHost || leftSpace >= ONE_HANDED_HOST_ZONE_MIN_DP) {
            OneHandedEmptySideMode.HOST_PASSTHROUGH
        } else {
            OneHandedEmptySideMode.SIDE_CONTROLS
        }
        return OneHandedSideState(mode, OneHandedSide.RIGHT, leftEdge, leftSpace)
    }

    if (leftSpace <= ONE_HANDED_DOCK_TOLERANCE_DP &&
        rightSpace >= ONE_HANDED_MIN_SIDE_RAIL_DP &&
        rightSpace > leftSpace + ONE_HANDED_DOCK_TOLERANCE_DP
    ) {
        val hingeSeparatesHost = fold != null && fold.vertical &&
            cardRightDp <= fold.left + 4f &&
            (hostWidthDp - rightEdge - fold.right) >= ONE_HANDED_HOST_ZONE_MIN_DP
        val mode = if (hingeSeparatesHost || rightSpace >= ONE_HANDED_HOST_ZONE_MIN_DP) {
            OneHandedEmptySideMode.HOST_PASSTHROUGH
        } else {
            OneHandedEmptySideMode.SIDE_CONTROLS
        }
        return OneHandedSideState(mode, OneHandedSide.LEFT, cardRightDp, rightSpace)
    }

    return OneHandedSideState(OneHandedEmptySideMode.NONE, null, 0f, 0f)
}

/**
 * 按当前可用窗口宽高、安全边距与铰链计算单手停靠的目标宽度和偏移；
 * 连紧凑单手布局都放不下时返回 null，交由调用方回退全宽键盘。
 */
internal fun computeOneHandedTarget(
    availableWidthDp: Int,
    preferredSide: OneHandedSide,
    leftCutoutDp: Float = 0f,
    rightCutoutDp: Float = 0f,
    fold: KeyboardFold? = null,
): OneHandedTarget? {
    if (availableWidthDp <= 0) return null
    val minW = keyboardWidthBounds(availableWidthDp).first
    val leftEdge = leftCutoutDp.coerceAtLeast(0f)
    val rightEdge = rightCutoutDp.coerceAtLeast(0f)
    val usableWidth = (availableWidthDp - leftEdge - rightEdge).coerceAtLeast(1f)

    val panels = if (fold != null && fold.vertical) {
        FoldKeyboardGeometry.splitPanels(fold, leftEdge, availableWidthDp - rightEdge)
    } else null

    if (panels != null) {
        val panelW = if (preferredSide == OneHandedSide.LEFT) panels.first else panels.second
        val otherPanelW = if (preferredSide == OneHandedSide.LEFT) panels.second else panels.first
        if (panelW >= minW.coerceAtMost(260) && otherPanelW >= ONE_HANDED_MIN_SIDE_RAIL_DP) {
            val panelInt = panelW.roundToInt().coerceAtMost(availableWidthDp)
            val targetW = panelInt.coerceIn(minW.coerceAtMost(panelInt), availableWidthDp)
            val travel = ((availableWidthDp - targetW) / 2f).roundToInt().coerceAtLeast(0)
            val offsetX = if (preferredSide == OneHandedSide.RIGHT) travel else -travel
            val mode = if (otherPanelW >= ONE_HANDED_HOST_ZONE_MIN_DP) {
                OneHandedEmptySideMode.HOST_PASSTHROUGH
            } else {
                OneHandedEmptySideMode.SIDE_CONTROLS
            }
            return OneHandedTarget(targetW, offsetX, preferredSide, mode)
        }
    }

    if (usableWidth - minW < ONE_HANDED_MIN_SIDE_RAIL_DP) return null

    val targetW: Int
    val mode: OneHandedEmptySideMode
    if (usableWidth >= minW + ONE_HANDED_HOST_ZONE_MIN_DP) {
        val maxDockW = (usableWidth - ONE_HANDED_HOST_ZONE_MIN_DP).roundToInt().coerceAtLeast(minW)
        targetW = ((usableWidth * 0.48f / 10f).roundToInt() * 10).coerceIn(minW, minOf(480, maxDockW).coerceAtLeast(minW))
        mode = OneHandedEmptySideMode.HOST_PASSTHROUGH
    } else {
        val desiredSide = (usableWidth * 0.18f).coerceIn(52f, 80f)
        val maxCompactW = (usableWidth - ONE_HANDED_MIN_SIDE_RAIL_DP).roundToInt().coerceAtLeast(minW)
        targetW = (usableWidth - desiredSide).roundToInt().coerceIn(minW, maxCompactW)
        mode = OneHandedEmptySideMode.SIDE_CONTROLS
    }
    val travel = ((availableWidthDp - targetW) / 2f).roundToInt().coerceAtLeast(0)
    val offsetX = if (preferredSide == OneHandedSide.RIGHT) travel else -travel
    return OneHandedTarget(targetW, offsetX, preferredSide, mode)
}

/**
 * 菜单「单手模式」打开时优先回到上次调好的单手宽度（[rememberedWidthDp]，0 = 没调过）：
 * 宽度仍在本窗口的合法范围（不小于最小键宽、另一侧至少留出侧栏宽）时贴 [side] 停靠；否则返回 null，
 * 交给 [computeOneHandedTarget] 按默认宽度算（转屏、换窗口大小后记的宽度放不下时不硬塞）。
 */
internal fun rememberedOneHandedTarget(
    availableWidthDp: Int,
    rememberedWidthDp: Int,
    side: OneHandedSide,
    fold: KeyboardFold? = null,
): OneHandedTarget? {
    if (availableWidthDp <= 0 || rememberedWidthDp <= 0) return null
    val minW = keyboardWidthBounds(availableWidthDp).first
    val maxW = (availableWidthDp - ONE_HANDED_MIN_SIDE_RAIL_DP).toInt()
    if (rememberedWidthDp < minW || rememberedWidthDp > maxW) return null
    val travel = ((availableWidthDp - rememberedWidthDp) / 2f).roundToInt().coerceAtLeast(0)
    val offsetX = if (side == OneHandedSide.RIGHT) travel else -travel
    val cardLeft = travel + offsetX.toFloat()
    val state = resolveOneHandedSideState(availableWidthDp.toFloat(), cardLeft, cardLeft + rememberedWidthDp, fold = fold)
    if (state.mode == OneHandedEmptySideMode.NONE) return null
    return OneHandedTarget(rememberedWidthDp, offsetX, side, state.mode)
}

/**
 * 菜单「单手模式」开关亮不亮：固定键盘（非悬浮、非分体、非全屏手写）贴着一侧停靠、另一侧空出来时算开着，
 * 和侧栏按钮出不出、服务里 toggleOneHandedMode 判断「已是单手」同一条规则（[resolveOneHandedSideState]）。
 */
internal fun oneHandedMenuActive(
    state: com.kingzcheung.xime.viewmodel.KeyboardUiState,
    hostWidthDp: Int,
    splitActive: Boolean,
): Boolean {
    if (state.isFloatingMode || splitActive || state.handwritingExpanded || hostWidthDp <= 0) return false
    val w = state.keyboardWidthDp.takeIf { it > 0 } ?: resolvedFixedKeyboardWidth(hostWidthDp, state.fixedWidthDp)
    val travel = ((hostWidthDp - w) / 2f).coerceAtLeast(0f)
    val cardLeft = travel + state.fixedOffsetX.toFloat().coerceIn(-travel, travel)
    return resolveOneHandedSideState(hostWidthDp.toFloat(), cardLeft, cardLeft + w, fold = KeyboardFoldState.fold)
        .mode != OneHandedEmptySideMode.NONE
}

/**
 * 键盘调节面板里的预览矩形（宿主 px）是不是单手停靠：和菜单「单手模式」、侧栏按钮同一条规则
 * （[resolveOneHandedSideState]），差不到 1dp 的整宽不算。
 */
internal fun isOneHandedResizeRect(
    rect: ResizeRect,
    hostWidthPx: Float,
    density: Float,
    fold: KeyboardFold? = KeyboardFoldState.fold,
): Boolean {
    if (hostWidthPx <= 0f || density <= 0f || rect.width >= hostWidthPx - density) return false
    return resolveOneHandedSideState(hostWidthPx / density, rect.left / density, rect.right / density, fold = fold)
        .mode != OneHandedEmptySideMode.NONE
}

/**
 * 键盘调节面板的「单手」按钮（他 12-13「单手按钮加上吧」）：预览已是单手就回到开单手前的样子 [returnTo]
 * （没记过才是整宽，见 [OneHandedReturn]）；否则和菜单「单手模式」
 * 一样，按上次调好的单手宽度（[rememberedWidthDp]，0 = 没调过）贴 [side] 停靠，放不下时用默认单手宽度。
 * 只改左右，高度和底边不动；点「确认」后由调节确认记下停靠侧和单手宽度。连默认单手宽度都放不下时返回 null。
 */
internal fun oneHandedResizeToggleRect(
    current: ResizeRect,
    hostWidthPx: Float,
    density: Float,
    rememberedWidthDp: Int,
    side: OneHandedSide,
    fold: KeyboardFold? = KeyboardFoldState.fold,
    returnTo: OneHandedReturn = OneHandedReturn.DEFAULT,
): ResizeRect? {
    if (hostWidthPx <= 0f || density <= 0f) return null
    val hostDp = (hostWidthPx / density).roundToInt().coerceAtLeast(1)
    if (isOneHandedResizeRect(current, hostWidthPx, density, fold)) {
        // 关单手：回到开单手前的样子（没记过才回铺满），不再一律拉满整宽（12-14 平板）。
        val (w, x) = oneHandedReturnFixedGeometry(hostDp, returnTo, fold)
        val width = (resolvedFixedKeyboardWidth(hostDp, w) * density).coerceAtMost(hostWidthPx)
        val left = (hostWidthPx / 2f + x * density - width / 2f).coerceIn(0f, hostWidthPx - width)
        return current.copy(left = left, right = left + width)
    }
    val target = rememberedOneHandedTarget(hostDp, rememberedWidthDp, side, fold)
        ?: computeOneHandedTarget(hostDp, side, fold = fold) ?: return null
    val width = (target.widthDp * density).coerceAtMost(hostWidthPx)
    val left = (hostWidthPx / 2f + target.offsetXDp * density - width / 2f).coerceIn(0f, hostWidthPx - width)
    return current.copy(left = left, right = left + width)
}

/** 镜像切换左右停靠偏移，返回新的 `(offsetXDp, newDockedSide)`。 */
internal fun mirroredOneHandedOffsetX(
    availableWidthDp: Int,
    cardWidthDp: Int,
    currentOffsetX: Int,
): Pair<Int, OneHandedSide> {
    val travel = ((availableWidthDp - cardWidthDp) / 2f).roundToInt().coerceAtLeast(0)
    return if (currentOffsetX >= 0) {
        -travel to OneHandedSide.LEFT
    } else {
        travel to OneHandedSide.RIGHT
    }
}

private fun sideContrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return if (la > lb) la / lb else lb / la
}

private fun readableSideTint(container: Color, preferred: Color): Color {
    if (sideContrast(container, preferred) >= 3.5f) return preferred
    return if (sideContrast(container, Color.Black) >= sideContrast(container, Color.White)) {
        Color.Black
    } else {
        Color.White
    }
}

private fun resolveSidePillColors(
    panelBg: Color?,
    functionBg: Color,
    keyBg: Color?,
    preferredText: Color,
    fallbackText: Color,
    borderBase: Color,
): Triple<Color, Color, Color?> {
    val bg = (panelBg ?: functionBg).copy(alpha = 1f)
    val base = (keyBg ?: functionBg).copy(alpha = 1f)
    val container = if (sideContrast(bg, base) >= 1.25f) base
    else {
        val liftTarget = if (bg.luminance() < 0.35f) Color.White else Color.Black
        lerp(base, liftTarget, if (bg.luminance() < 0.35f) 0.14f else 0.08f)
    }
    val tintPreferred = preferredText.copy(alpha = 1f).takeIf { sideContrast(container, it) >= 3.5f }
        ?: fallbackText.copy(alpha = 1f)
    val tint = readableSideTint(container, tintPreferred)
    val border = if (sideContrast(bg, container) < 1.15f) borderBase.copy(alpha = 0.16f) else null
    return Triple(container, tint, border)
}

/**
 * Gboard 样式的空侧单手竖排按钮：换边（←/→）、恢复全宽（⤢）、调节尺寸（Tune）。
 * 按钮使用与键帽一致的实心浮层底色，避免半透明混底发灰或生硬描边。
 */
@Composable
internal fun OneHandedSideRail(
    sideState: OneHandedSideState,
    @Suppress("UNUSED_PARAMETER") sidesFilled: Boolean,
    onSwitchSide: () -> Unit,
    onExpand: () -> Unit,
    onResize: () -> Unit,
    onHapticFeedback: (() -> Unit)? = null,
    onBoundsPositioned: (List<AndroidRect>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = LocalKeyboardPalette.current
    val baseFn = palette?.function ?: MaterialTheme.colorScheme.surfaceVariant
    val baseText = palette?.functionText ?: MaterialTheme.colorScheme.onSurfaceVariant
    val borderBase = palette?.text ?: MaterialTheme.colorScheme.onSurface
    val (containerColor, iconTint, borderColor) = resolveSidePillColors(
        panelBg = palette?.background,
        functionBg = baseFn,
        keyBg = palette?.key,
        preferredText = palette?.text ?: baseText,
        fallbackText = baseText,
        borderBase = borderBase,
    )

    val buttonSizeDp = (sideState.railWidthDp - 12f).coerceIn(34f, 44f)
    val buttonSize = buttonSizeDp.dp
    val iconSize = (buttonSizeDp * 0.52f).dp
    val gap = if (sideState.railWidthDp >= 56f) 16.dp else 12.dp

    val switchIcon = if (sideState.dockedSide == OneHandedSide.RIGHT) {
        Icons.AutoMirrored.Filled.ArrowBack
    } else {
        Icons.AutoMirrored.Filled.ArrowForward
    }
    val switchDescription = if (sideState.dockedSide == OneHandedSide.RIGHT) {
        "切换到左手单手"
    } else {
        "切换到右手单手"
    }

    val currentOnBounds by rememberUpdatedState(onBoundsPositioned)
    val buttonRects = remember { arrayOfNulls<AndroidRect>(3) }

    fun reportSlot(index: Int, rect: AndroidRect) {
        if (buttonRects[index] != rect) {
            buttonRects[index] = rect
            currentOnBounds(buttonRects.filterNotNull())
        }
    }

    DisposableEffect(Unit) {
        onDispose { currentOnBounds(emptyList()) }
    }

    @Composable
    fun RailButton(
        index: Int,
        tag: String,
        description: String,
        icon: ImageVector,
        onClick: () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .size(buttonSize)
                .clip(CircleShape)
                .background(containerColor, CircleShape)
                .then(if (borderColor != null) Modifier.border(0.75.dp, borderColor, CircleShape) else Modifier)
                .testTag(tag)
                .semantics { contentDescription = description }
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    reportSlot(
                        index,
                        AndroidRect(
                            b.left.roundToInt(),
                            b.top.roundToInt(),
                            b.right.roundToInt(),
                            b.bottom.roundToInt(),
                        ),
                    )
                }
                .clickable {
                    onHapticFeedback?.invoke()
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }

    Column(
        modifier = modifier
            .absoluteOffset(x = sideState.railLeftDp.dp)
            .width(sideState.railWidthDp.dp)
            .fillMaxHeight()
            .testTag("one-handed-side-rail"),
        verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RailButton(
            index = 0,
            tag = "one-handed-switch-side",
            description = switchDescription,
            icon = switchIcon,
            onClick = onSwitchSide,
        )
        RailButton(
            index = 1,
            tag = "one-handed-expand",
            description = "恢复全宽",
            icon = Icons.Filled.OpenInFull,
            onClick = onExpand,
        )
        RailButton(
            index = 2,
            tag = "one-handed-resize",
            description = "键盘调节",
            icon = Icons.TwoTone.Tune,
            onClick = onResize,
        )
    }
}
