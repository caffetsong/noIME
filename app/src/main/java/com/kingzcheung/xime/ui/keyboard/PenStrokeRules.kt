package com.kingzcheung.xime.ui.keyboard

import kotlin.math.hypot

/**
 * 笔按下以后这一下是点键还是写字：离按下点走满 [claimPx] 算写字；先按住不动超过 [holdMs] 再动的留给长按（选角标、长按菜单）。
 * 只看距离，不看键：九键、笔画键盘、自建布局都一样。
 */
internal class PenStrokeClaim(
    private val claimPx: Float,
    private val holdMs: Long,
    private val startX: Float,
    private val startY: Float,
    private val downTime: Long,
) {
    var claimed = false
        private set
    var abandoned = false
        private set

    /** 加入一个点；返回这一下是否刚刚确认为写字。 */
    fun move(x: Float, y: Float, time: Long): Boolean {
        if (claimed || abandoned) return false
        if (hypot(x - startX, y - startY) < claimPx) return false
        if (time - downTime > holdMs) {
            abandoned = true
            return false
        }
        claimed = true
        return true
    }
}

/**
 * 键盘上的防手掌误触：笔按着时、或笔刚离开（悬停也算，笔悬停时系统会一直报位置）[WINDOW_MS] 内，手指落下不算。
 * 键盘上比手写板（[StylusPresence] 1 秒）短：写完马上用手指点空格上屏不能被挡。
 */
internal class KeyboardPalmGuard(private val windowMs: Long = WINDOW_MS) {
    private var penPressed = false
    private var lastPenAt = Long.MIN_VALUE / 2

    /** 看到笔的事件（按着、悬停、抬起）。 */
    fun pen(pressed: Boolean, now: Long) {
        penPressed = pressed
        lastPenAt = now
    }

    fun rejectsTouch(now: Long): Boolean = penPressed || now - lastPenAt < windowMs

    companion object { const val WINDOW_MS = 400L }
}
