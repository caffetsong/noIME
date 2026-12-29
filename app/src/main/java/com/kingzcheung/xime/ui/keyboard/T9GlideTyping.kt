package com.kingzcheung.xime.ui.keyboard

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.ceil

internal val LocalT9GlideKeys = staticCompositionLocalOf<MutableMap<Char, Rect>?> { null }
/** 九键邻键表（「九键打字时纠错」开着时才有），见 [com.kingzcheung.xime.keyboard.NineKeyNeighbors]。 */
internal val LocalT9KeyNeighbors = staticCompositionLocalOf<com.kingzcheung.xime.keyboard.NineKeyNeighbors?> { null }

/**
 * Decides when a touch becomes a glide (it reached another digit key).
 * The digits it crosses are no longer what gets typed: the whole path goes to [t9GlideTyping]'s callback,
 * which matches it against the dictionary (a line from 9 to 4 passes over 8 or 5 but means 94).
 * Sample segments as well as events so the same path on a slower touchscreen behaves the same.
 *
 * 手指出了数字区不再作废（他 11-23「只能在九宫格里面滑，稍微出界一点点就被直接中断，体验极差」）：
 * 以前一碰到左栏、功能键、1 键（不是滑行键，2 斜着划到 4 就擦过它）或键区外，整笔扔掉。现在出界的点按数字区的边算
 * （[clamp]），抬手才结束。鼠标可以沿外沿继续划，显示与识别共用 [point]。
 */
internal class DigitStroke(
    private val keys: Map<Char, Rect>,
    down: Offset,
    first: Char,
    private val mouse: Boolean = false,
) {
    private val keySize = keys.values.minOf { it.minDimension }
    private val step = (keySize / 4f).coerceAtLeast(1f)
    /** 数字区（2～9 键合起来的外框）。 */
    private val grid = keys.values.reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
    private val centers = if (mouse) Rect(keys.values.minOf { it.center.x }, keys.values.minOf { it.center.y },
        keys.values.maxOf { it.center.x }, keys.values.maxOf { it.center.y }) else null
    private val start = project(down)
    var point = start
        private set
    val digits = StringBuilder().append(first)
    /** 手指离按下点最远走了多远（键盘坐标）。 */
    private var reach = 0f

    /**
     * 算不算滑行：进了另一个数字键的中间，而且离按下点至少 [CLAIM_KEY_FRACTION] 个键高（用户 11-09：九键开了
     * 滑行根本打不了字，滑一点就判成滑行）。以前只看进没进另一个键，手指落在键边上一抖就够了，点按被吞掉；
     * 现在从键边起滑要多走大半个键。从键中间滑到相邻键中间本来就超过这个距离，正常滑行和以前一样。
     */
    val claimed: Boolean get() = digits.length > 1 && reach >= keySize * CLAIM_KEY_FRACTION

    /** 出了数字区的点拉回到数字区的边上；区内（含键缝、1 键的位置）照原样。 */
    fun clamp(point: Offset): Offset = Offset(point.x.coerceIn(grid.left, grid.right), point.y.coerceIn(grid.top, grid.bottom))

    // 两端键中心之间保持 1:1。外半格加上格外 1/4 格，压进键中心外侧的 1/4 格。
    // 最远仍落在边键的有效区内；横纵独立，贴边时沿边的移动不受限。
    private fun project(raw: Offset): Offset {
        val inner = centers ?: return clamp(raw)
        fun axis(value: Float, low: Float, high: Float, first: Float, last: Float): Float = when {
            value < first -> first - minOf((first - value) / 3f, (first - low) / 2f)
            value > last -> last + minOf((value - last) / 3f, (high - last) / 2f)
            else -> value
        }
        return Offset(axis(raw.x, grid.left, grid.right, inner.left, inner.right),
            axis(raw.y, grid.top, grid.bottom, inner.top, inner.bottom))
    }

    fun move(end: Offset) {
        val target = project(end)
        val distancePoint = if (mouse) target else end
        reach = maxOf(reach, (distancePoint - start).getDistance())
        val previous = point
        if (target == previous) return
        val count = ceil((target - previous).getDistance() / step).toInt().coerceAtLeast(1)
        for (i in 1..count) {
            val point = lerp(previous, target, i.toFloat() / count)
            val hit = keys.entries.firstOrNull { it.value.contains(point) } ?: continue
            if (hit.key != digits.last() && hit.value.deflate(hit.value.minDimension * CORE_INSET).contains(point)) {
                digits.append(hit.key)
            }
        }
        point = target
    }

    companion object {
        /** 进了键的这一圈以内才算到了这个键（四边各缩进键高的这个比例）。 */
        const val CORE_INSET = 0.18f
        /** 离按下点至少这么多个键高才算滑行。 */
        const val CLAIM_KEY_FRACTION = 0.6f
    }
}

@Composable
internal fun Modifier.t9GlideTyping(
    keys: Map<Char, Rect>?, trail: GlideTrail, rootOrigin: () -> Offset,
    admission: () -> Long?, onStroke: (xs: FloatArray, ys: FloatArray) -> Unit,
    onProgress: ((points: () -> GlideTrace) -> Unit)? = null,
    onEnd: (() -> Unit)? = null,
    onTimedStroke: ((GlideTrace) -> Unit)? = null,
): Modifier {
    val origin = rememberUpdatedState(rootOrigin)
    val ticket = rememberUpdatedState(admission)
    val submit = rememberUpdatedState(onStroke)
    val timedSubmit = rememberUpdatedState(onTimedStroke)
    val progress = rememberUpdatedState(onProgress)
    val finish = rememberUpdatedState(onEnd)
    // 「长按输入」时数字按满设定时长就已上屏，之后再拖动不能又滑出一串键。
    val holdMs = rememberUpdatedState(LocalKeyboardInputPreferences.current.glideHoldMs)
    if (keys == null) return this
    return pointerInput(keys, trail) {
        awaitEachGesture {
            var next: PointerInputChange? = awaitFirstDown(false, PointerEventPass.Initial)
            // 先点一个数字键紧接着就划（用户 11-11「先打一个字再划…划了就没了」）：点键的手指还没抬，划的手指已经按下。
            // 以前看到第二根手指就放弃整次触摸，这一划什么都不出；现在没接管时改跟后按下的那根，前一根照常按点按算。
            while (next != null) {
                val down: PointerInputChange = next ?: break
                next = null
                if (!currentEvent.allowsGlide(down)) break
                val startSlop = glideStartSlop(down)
                val offset = origin.value()
                val first = keys.entries.firstOrNull { it.value.contains(down.position + offset) }
                val editor = ticket.value()
                if (first == null || editor == null) {
                    next = awaitNextDown(null)
                    continue
                }
                val mouse = down.type == PointerType.Mouse
                val stroke = DigitStroke(keys.toMap(), down.position + offset, first.key, mouse)
                val path = arrayListOf(if (mouse) stroke.point - offset else down.position)
                val times = arrayListOf(down.uptimeMillis)
                var moved = false
                var claimed = false
                var submitted = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        // 只看新按下的手指：改跟过来时前一根（点键的）多半还按着，不能因为它又放弃。
                        val another = event.changes.firstOrNull { it.id != down.id && it.changedToDownIgnoreConsumed() }
                        if (another != null) {
                            // Once the first button yielded to the glide, discard the whole cancelled
                            // stroke, including the second down. Before takeover, follow the newer finger.
                            if (claimed) {
                                event.changes.forEach { it.consume() }
                                while (true) {
                                    val remaining = awaitPointerEvent(PointerEventPass.Initial)
                                    remaining.changes.forEach { it.consume() }
                                    if (remaining.changes.none { it.pressed }) break
                                }
                            } else next = another
                            break
                        }
                        if (change == null || change.isConsumed) { next = awaitNextDown(event); break }
                        if (!event.allowsGlide(down, change)) {
                            change.consume()
                            break
                        }
                        if (!moved && change.uptimeMillis - down.uptimeMillis >= holdMs.value) { next = awaitNextDown(event); break }
                        if (!moved) {
                            val delta = change.position - down.position
                            // 鼠标与按键取消长按的分轴判定一致，触摸仍沿用原来的径向距离。
                            moved = if (mouse)
                                kotlin.math.abs(delta.x) > startSlop || kotlin.math.abs(delta.y) > startSlop
                            else delta.getDistance() > startSlop
                        }
                        for ((position, time) in change.historical.map { it.position to it.uptimeMillis } + (change.position to change.uptimeMillis)) {
                            stroke.move(position + offset)
                            val sample = if (mouse) stroke.point - offset else position
                            if (path.last() != sample) {
                                path += sample
                                times += time
                            }
                        }
                        claimed = claimed || stroke.claimed
                        if (claimed) change.consume() // the original button drops its tap/flick on this same event
                        if (origin.value() != offset || ticket.value() != editor) break
                        if (!change.pressed) {
                            // Root coordinates, same as the key rectangles.
                            if (claimed) {
                                submitted = true
                                // 出了数字区的点拉回边上再认：抬手时甩出键区、贴着左栏划，起止点照样对得上键。
                                val inside = path.map { stroke.clamp(it + offset) }
                                val xs = FloatArray(inside.size) { inside[it].x }
                                val ys = FloatArray(inside.size) { inside[it].y }
                                val ts = times.toLongArray()
                                // 「贡献滑行轨迹」页开着时才有人收，平时直接返回。
                                if (com.kingzcheung.xime.glide.GlideSampleRecorder.listener != null)
                                    com.kingzcheung.xime.glide.GlideSampleRecorder.record("t9", keys.mapValues { (_, r) ->
                                        com.kingzcheung.xime.keyboard.LetterKeyRect(r.left, r.top, r.width, r.height) }, xs, ys, ts)
                                val timed = timedSubmit.value
                                if (timed != null) timed(GlideTrace(xs, ys, ts)) else submit.value(xs, ys)
                            } else next = awaitNextDown(event)
                            break
                        }
                        if (claimed) {
                            if (trail.points.isEmpty()) trail.startGesture()
                            trail.points = path.toList()
                            progress.value?.invoke {
                                val inside = path.map { stroke.clamp(it + offset) }
                                GlideTrace(FloatArray(inside.size) { inside[it].x }, FloatArray(inside.size) { inside[it].y }, times.toLongArray())
                            }
                        }
                    }
                } finally {
                    if (claimed && !submitted) finish.value?.invoke()
                    trail.points = emptyList()
                }
            }
        }
    }
}
