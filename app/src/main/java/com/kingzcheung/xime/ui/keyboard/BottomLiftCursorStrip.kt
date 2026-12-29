package com.kingzcheung.xime.ui.keyboard

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.theme.LocalKeyboardPalette
import kotlin.math.abs

/**
 * 固定键盘的底部留白（「调节键盘」里往上拖出来的那一条）。
 * 打开「底部留白滑动移动光标」后，在这一条上左右滑动移动光标，按住 Shift 滑是扩选（同长按空格）；
 * 按住不动约 1 秒进选字：这一条变成主题色、振一下，接着左右滑就是选中文字（11-27 他：长按要另一种反馈，
 * 时间稍长，比如 1 秒，加非线性动画和震动）。点一下或竖着滑什么都不做。关着时就是原来的空白（用户 10-31 要求，默认关）。
 * 开着时平时与键盘底色保持一致，中间画一道短横让人知道这里能滑（不画外框底色，12-10）；
 * 滑的时候手指下面跟着一团渐变，开始移光标时振一下，每移一格照旧按「光标每移一字振动一下」。
 * 每一格走的是和空格同一条移光标路径（拖动中只读一次输入框，排着的格子合并执行）。
 */
@Composable
internal fun BottomLiftSpacer(heightDp: Int, cursorEnabled: Boolean, onCursorMove: ((Int) -> Unit)?) {
    if (heightDp <= 0) return
    val base = Modifier.fillMaxWidth().height(heightDp.dp)
    Spacer(if (cursorEnabled && onCursorMove != null) base.bottomLiftCursor(onCursorMove) else base)
}

/** 共用底栏时按实际可见的按钮边界留出点击区，滚动、拖动换位后也跟着更新。 */
@Composable
internal fun Modifier.bottomLiftCursor(
    onCursorMove: (Int) -> Unit,
    buttonsInRoot: (() -> List<Rect>)? = null,
): Modifier {
    val currentButtons by rememberUpdatedState(buttonsInRoot)
    var originX by remember { mutableFloatStateOf(0f) }
    val shared = buttonsInRoot != null
    val prefs = LocalKeyboardInputPreferences.current
    val currentMove by rememberUpdatedState(onCursorMove)
    val cursorUnitPx = rememberCursorUnitPx()
    val view = LocalView.current
    val rootView = view.rootView
    val palette = LocalKeyboardPalette.current
    val ink = palette?.text ?: MaterialTheme.colorScheme.onSurface
    val accent = palette?.accent ?: MaterialTheme.colorScheme.primary

    var phase by remember { mutableStateOf(BottomLiftPhase.IDLE) }
    var touchX by remember { mutableFloatStateOf(0f) }
    // 按住时从手指处向两边慢慢铺开、越铺越快（先慢后快），满 1 秒正好铺满进选字；松手很快收回。
    val charge by animateFloatAsState(
        targetValue = if (phase == BottomLiftPhase.PRESSING || phase == BottomLiftPhase.SELECT) 1f else 0f,
        animationSpec = if (phase == BottomLiftPhase.PRESSING) tween(BOTTOM_LIFT_SELECT_MS.toInt(), easing = FastOutLinearInEasing)
            else tween(160), label = "bottom-lift-charge")
    // 进选字那一下弹一下（弹簧略过头再回来）。
    val select by animateFloatAsState(
        targetValue = if (phase == BottomLiftPhase.SELECT) 1f else 0f,
        animationSpec = if (phase == BottomLiftPhase.SELECT) spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)
            else tween(160), label = "bottom-lift-select")
    val drag by animateFloatAsState(
        targetValue = if (phase == BottomLiftPhase.CURSOR || phase == BottomLiftPhase.SELECT) 1f else 0f,
        animationSpec = tween(120), label = "bottom-lift-drag")

    val drawn = testTag("bottom-lift-cursor").onGloballyPositioned { originX = it.positionInRoot().x }.drawBehind {
        val inset = 6.dp.toPx().coerceAtMost(size.width / 4)
        val radius = CornerRadius(minOf(8.dp.toPx(), size.height / 2))
        val hint = bottomLiftHintAlpha(drag, select)
        // 不论是否与底部按钮共用，平时一律透出键盘原底色，不画浅色外框；短横只画在空处，没有足够空间就不画。
        val pillW = 28.dp.toPx(); val pillH = minOf(3.dp.toPx(), size.height / 3)
        val centerX = bottomLiftHintCenter(size.width, pillW + 6.dp.toPx(), originX, currentButtons?.invoke().orEmpty())
        if (centerX != null) drawRoundRect(ink.copy(alpha = 0.24f * hint),
            topLeft = Offset(centerX - pillW / 2, (size.height - pillH) / 2),
            size = Size(pillW, pillH), cornerRadius = CornerRadius(pillH / 2))
        // 按住蓄力：主题色从手指处向两边铺开。
        if (charge > 0f) {
            val half = (size.width * charge).coerceAtLeast(1f)
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = 0.32f * charge), Color.Transparent),
                startX = touchX - half, endX = touchX + half))
        }
        // 选字：整条变主题色，高度随弹簧略鼓出再回来。
        if (select > 0f) {
            val h = (size.height * (0.55f + 0.45f * select)).coerceIn(0f, size.height)
            drawRoundRect(accent.copy(alpha = (0.24f * select).coerceIn(0f, 0.3f)), topLeft = Offset(inset, (size.height - h) / 2),
                size = Size(size.width - inset * 2, h), cornerRadius = radius)
        }
        // 滑动：手指下面跟着一团渐变（选字时是主题色）。
        if (drag > 0f) {
            val half = 72.dp.toPx()
            val color = if (phase == BottomLiftPhase.SELECT || select > 0.5f) accent else ink
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, color.copy(alpha = 0.2f * drag), Color.Transparent),
                startX = touchX - half, endX = touchX + half))
        }
    }

    return drawn.pointerInput(prefs.cursorStepDp, prefs.cursorSwipeLines, cursorUnitPx, shared) {
        val pass = if (shared) PointerEventPass.Initial else PointerEventPass.Main
        val fallbackStepPx = prefs.cursorStepDp * cursorUnitPx
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (shared) {
                val x = originX + down.position.x
                if (down.isConsumed || currentButtons?.invoke()?.any { x in it.left..it.right } == true) return@awaitEachGesture
                // 从空位起手交给移光标，避免长按选字同时触发下面那层的拖动排序。
                down.consume()
            }
            val slop = viewConfiguration.touchSlop
            val steps = CursorStepAccumulator(fallbackStepPx)
            var lastX = down.position.x
            var started = BottomLiftPhase.IDLE
            touchX = down.position.x
            phase = BottomLiftPhase.PRESSING
            try {
                // 先等：横着滑过 slop → 移光标；按满 1 秒没动 → 选字；松手、被别人用掉、先竖着走 → 什么都不做。
                val decided = withTimeoutOrNull(BOTTOM_LIFT_SELECT_MS) {
                    var result: BottomLiftPhase? = null
                    while (result == null) {
                        val change = awaitPointerEvent(pass).changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed || change.isConsumed) { result = BottomLiftPhase.IDLE; break }
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        // 先竖着走的不是移光标（比如从这里往上划），放手不管。
                        if (abs(dy) > slop && abs(dy) > abs(dx)) result = BottomLiftPhase.IDLE
                        else if (abs(dx) > slop) {
                            change.consume()
                            lastX = change.position.x
                            touchX = lastX
                            result = BottomLiftPhase.CURSOR
                        }
                    }
                    result
                } ?: BottomLiftPhase.SELECT
                if (decided == BottomLiftPhase.IDLE) return@awaitEachGesture
                started = decided
                phase = decided
                view.performHapticFeedback(if (decided == BottomLiftPhase.SELECT) HapticFeedbackConstants.LONG_PRESS
                    else HapticFeedbackConstants.CLOCK_TICK)
                SpaceCursorShift.begin(select = decided == BottomLiftPhase.SELECT)
                CursorLineMetrics.request()
                if (decided == BottomLiftPhase.CURSOR) {
                    steps.stepPx = lineCursorStepPx(rootView.width / 2f, prefs.cursorSwipeLines,
                        CursorLineMetrics.charsPerLine, fallbackStepPx, cursorUnitPx)
                    currentMove(steps.startDrag(lastX - down.position.x, slop))
                }
                while (true) {
                    val change = awaitPointerEvent(pass).changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) {
                        SpaceAfterCursorGuard.mark(change.uptimeMillis)
                        break
                    }
                    touchX = change.position.x
                    steps.stepPx = lineCursorStepPx(rootView.width / 2f, prefs.cursorSwipeLines,
                        CursorLineMetrics.charsPerLine, fallbackStepPx, cursorUnitPx)
                    val n = steps.move(change.position.x - lastX)
                    lastX = change.position.x
                    if (n != 0) {
                        currentMove(n)
                        SpaceAfterCursorGuard.mark(change.uptimeMillis)
                    }
                }
            } finally {
                if (started != BottomLiftPhase.IDLE) SpaceCursorShift.end()
                phase = BottomLiftPhase.IDLE
            }
        }
    }
}

/** 提示线只在中间留白时出现。中间有按钮时两侧留白仍可滑动，不在边上画出额外的“按钮”。 */
internal fun bottomLiftHintCenter(width: Float, needed: Float, originX: Float, buttons: List<Rect>): Float? {
    if (width < needed) return null
    val middle = originX + width / 2f
    return if (buttons.any { it.width > 0f && it.left < middle + needed / 2f && it.right > middle - needed / 2f })
        null else width / 2f
}
