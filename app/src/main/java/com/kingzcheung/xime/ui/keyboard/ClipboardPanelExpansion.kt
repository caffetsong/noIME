package com.kingzcheung.xime.ui.keyboard

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 上拉后停的高度（他 12-13「剪贴板自定义大小 无效」）：存成上拉范围里的比例，1 = 最高，横竖屏、键盘高度变了照比例算。
 * 剪贴板、拆词页、排列页共用。
 */
internal const val CLIPBOARD_PANEL_PULL_KEY = "panel_pull_share"

internal fun clipboardPanelPull(prefs: android.content.SharedPreferences): Float =
    clipboardPanelShare(prefs.getFloat(CLIPBOARD_PANEL_PULL_KEY, 1f))

internal val LocalClipboardPanelExpansion = staticCompositionLocalOf<ClipboardPanelExpansion?> { null }

internal class ClipboardPanelExpansion(
    private val bounds: ClipboardPanelBounds,
    private val scope: CoroutineScope,
    private val onExpandedChange: (Boolean) -> Unit,
) {
    val collapsedHeight: Int get() = bounds.collapsed
    val expandedHeight: Int get() = bounds.expanded
    val canExpand: Boolean get() = bounds.expanded > bounds.collapsed
    var height by mutableFloatStateOf(bounds.collapsed.toFloat())
        private set
    // Only endpoint changes resize fixed cards; intermediate drag heights resize the viewport.
    var contentHeight by mutableIntStateOf(bounds.collapsed)
        private set
    var isInMotion by mutableStateOf(false)
        private set
    /**
     * The pulled-up height the user left it at, as a share of the range (1 = highest). Whoever stores it
     * sets it and [onPullChange]; reopening or the ⋯ menu's 展开 goes back to it.
     */
    var pull: Float = 1f
        set(value) { field = clipboardPanelShare(value) }
    var onPullChange: ((Float) -> Unit)? = null
    private var motionGeneration = 0L
    private var expandedTarget = false
    private var animation: Job? = null
    private var drag: ClipboardPanelDrag? = null

    fun beginDrag(screenY: Float) {
        motionGeneration++
        animation?.cancel()
        isInMotion = true
        drag = ClipboardPanelDrag(bounds, height, screenY)
    }

    fun dragTo(screenY: Float) {
        drag?.let { height = it.heightAt(screenY) }
    }

    /** [free]: the panel rests where it is let go ([ClipboardPanelBounds.settle]); the list-top pull-down only collapses or not. */
    fun finishDrag(cancelled: Boolean = false, velocityY: Float = 0f, free: Boolean = true) {
        val finishedDrag = drag ?: return
        drag = null
        if (cancelled) {
            setExpanded(expandedTarget)
            return
        }
        if (!free) {
            setExpanded(bounds.shouldExpand(height, finishedDrag.startHeight, expandedTarget, velocityY), -velocityY)
            return
        }
        val rest = bounds.settle(height, finishedDrag.startHeight, expandedTarget, velocityY)
        if (rest != null) {
            val share = bounds.shareOf(rest)
            if (share != pull) {
                pull = share
                onPullChange?.invoke(pull)
            }
        }
        setExpanded(rest != null, -velocityY)
    }

    fun setExpanded(expanded: Boolean, initialVelocity: Float = 0f) {
        animateTo(expanded, initialVelocity)
        onExpandedChange(expanded)
    }

    fun animateTo(expanded: Boolean, initialVelocity: Float = 0f) {
        if (drag != null || (expandedTarget == expanded && animation?.isActive == true)) return
        expandedTarget = expanded
        val generation = ++motionGeneration
        animation?.cancel()
        contentHeight = if (expanded) bounds.pulled(pull) else bounds.collapsed
        val target = contentHeight.toFloat()
        val velocity = initialVelocity.takeIf { it.isFinite() }?.coerceIn(-4000f, 4000f) ?: 0f
        if (abs(height - target) <= 0.5f && abs(velocity) < 50f) {
            height = target
            isInMotion = false
            return
        }
        isInMotion = true
        // 带手势速度松手时接续物理弹簧（无回弹临界阻尼），避免急刹顿挫；点按切换沿用统一面板曲线。
        val spec = if (abs(velocity) >= 1f) {
            spring(dampingRatio = 1f, stiffness = 900f, visibilityThreshold = 0.5f)
        } else {
            keyboardPanelMotion(expanded)
        }
        animation = scope.launch {
            try {
                animate(height, target, initialVelocity = velocity, animationSpec = spec) { value, _ ->
                    height = bounds.clamp(value)
                }
                height = target
            } finally {
                // An interrupted animation must not unfreeze a new drag or settling animation.
                if (generation == motionGeneration && drag == null) isInMotion = false
            }
        }
    }

    fun dispose() {
        motionGeneration++
        drag = null
        animation?.cancel()
        isInMotion = false
    }
}

@Composable
internal fun rememberClipboardPanelExpansion(
    enabled: Boolean,
    sessionId: Long,
    bounds: ClipboardPanelBounds,
    expanded: Boolean,
    pull: Float = 1f,
    onPullChange: (Float) -> Unit = {},
    onExpandedChange: (Boolean) -> Unit,
): ClipboardPanelExpansion? {
    val scope = rememberCoroutineScope()
    val latestChange by rememberUpdatedState(onExpandedChange)
    val latestPullChange by rememberUpdatedState(onPullChange)
    val panel = remember(enabled, sessionId, bounds) {
        if (enabled) ClipboardPanelExpansion(bounds, scope) { latestChange(it) }.also {
            it.pull = pull
            it.onPullChange = { share -> latestPullChange(share) }
        } else null
    }
    DisposableEffect(panel) { onDispose { panel?.dispose() } }
    LaunchedEffect(panel, expanded) {
        if (panel == null) {
            if (expanded) latestChange(false)
        } else panel.animateTo(expanded)
    }
    return panel
}

/** Header dragging uses root coordinates inside the stable IME container to avoid per-frame JNI & window-move jitter. */
internal fun Modifier.clipboardPanelExpandGesture(): Modifier = composed {
    val panel = LocalClipboardPanelExpansion.current
    if (panel == null) this else {
        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        onGloballyPositioned { coordinates[0] = it }.pointerInput(panel) {
            fun rootY(localY: Float): Float? = coordinates[0]
                ?.takeIf { it.isAttached }?.localToRoot(Offset(0f, localY))?.y?.div(density)
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val startY = rootY(down.position.y) ?: return@awaitEachGesture
                // Keep the samples before touch slop too: a short flick may have only
                // one move left after activation, which is insufficient for velocity fitting.
                val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, Offset(0f, startY)) }
                var dragging = false
                var finished = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        change.historical.forEach { sample ->
                            rootY(sample.position.y)?.let { hy ->
                                velocity.addPosition(sample.uptimeMillis, Offset(0f, hy))
                            }
                        }
                        val y = rootY(change.position.y) ?: break
                        velocity.addPosition(change.uptimeMillis, Offset(0f, y))
                        if (!dragging && change.pressed && abs(y - startY) > viewConfiguration.touchSlop / density) {
                            panel.beginDrag(startY)
                            dragging = true
                        }
                        if (dragging) {
                            panel.dragTo(y)
                            change.consume()
                        }
                        if (!change.pressed) { finished = true; break }
                        if (!dragging) {
                            val finalChange = awaitPointerEvent(PointerEventPass.Final)
                                .changes.firstOrNull { it.id == down.id }
                            if (finalChange == null || finalChange.isConsumed) break
                        }
                    }
                } finally {
                    if (dragging) panel.finishDrag(cancelled = !finished, velocityY = velocity.calculateVelocity().y)
                }
            }
        }
    }
}


/** Only a downward drag starting at the top of an expanded list may resize it.
 * Observe Initial without consuming until the direction is decided, so card taps,
 * long presses, horizontal categories and ordinary list scrolls retain ownership.
 */
internal fun Modifier.clipboardPanelCollapseGesture(enabled: Boolean, atTop: () -> Boolean): Modifier = composed {
    val panel = LocalClipboardPanelExpansion.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentAtTop by rememberUpdatedState(atTop)
    if (panel == null) this else {
        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        onGloballyPositioned { coordinates[0] = it }.pointerInput(panel) {
            fun rootPoint(local: Offset): Offset? = coordinates[0]?.takeIf { it.isAttached }
                ?.localToRoot(local)?.div(density)
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!currentEnabled || !currentAtTop() || panel.height <= panel.collapsedHeight) return@awaitEachGesture
                val start = rootPoint(down.position) ?: return@awaitEachGesture
                val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, start) }
                var dragging = false
                var finished = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.id != down.id && it.pressed }) break
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || !currentEnabled) break
                        change.historical.forEach { sample ->
                            rootPoint(sample.position)?.let { hp ->
                                velocity.addPosition(sample.uptimeMillis, hp)
                            }
                        }
                        val point = rootPoint(change.position) ?: break
                        velocity.addPosition(change.uptimeMillis, point)
                        if (!dragging) {
                            // A shown long-press menu belongs to the card even if the finger later moves.
                            if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                            val delta = point - start
                            val slop = viewConfiguration.touchSlop / density
                            if (abs(delta.x) > slop || abs(delta.y) > slop) {
                                if (delta.y <= slop || delta.y <= abs(delta.x) * 1.1f || !currentAtTop()) break
                                panel.beginDrag(start.y)
                                dragging = true
                            }
                        }
                        if (dragging) {
                            panel.dragTo(point.y)
                            change.consume()
                        }
                        if (!change.pressed) { finished = true; break }
                        if (!dragging) {
                            val finalChange = awaitPointerEvent(PointerEventPass.Final)
                                .changes.firstOrNull { it.id == down.id }
                            if (finalChange == null || finalChange.isConsumed) break
                        }
                    }
                } finally {
                    if (dragging) panel.finishDrag(cancelled = !finished, velocityY = velocity.calculateVelocity().y, free = false)
                }
            }
        }
    }
}

/** Keep the covered keyboard at its normal measured size while the clipboard grows above it.
 * The slot still fills the panel, so overlays/candidate reveals retain their current bounds.
 */
internal fun Modifier.clipboardUnderlaySize(panel: ClipboardPanelExpansion?, totalHeightDp: Int): Modifier = composed {
    if (panel == null) this else {
        val density = LocalDensity.current
        val normalSlot = remember(panel, density.density) { intArrayOf(-1, -1) }
        layout { measurable, constraints ->
            if (normalSlot[0] != constraints.maxWidth) {
                normalSlot[0] = constraints.maxWidth
                val liveTotalPx = (panel.height * density.density).roundToInt()
                val chrome = (liveTotalPx - constraints.maxHeight).coerceAtLeast(0)
                normalSlot[1] = (with(density) { panel.collapsedHeight.dp.roundToPx() } - chrome).coerceAtLeast(0)
            }
            val height = normalSlot[1].coerceAtMost(constraints.maxHeight)
            val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeable.placeRelative(0, constraints.maxHeight - height)
            }
        }
    }
}
