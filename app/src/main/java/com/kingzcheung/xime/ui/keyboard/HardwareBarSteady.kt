package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.service.HardwareCursorAnchor

/**
 * 实体键盘浮条打字时稳住（用户 11-20：固定在底部，每打一个字母浮条就乱晃、宽度在变、停不下来，
 * 还挡住输入框；想要 Gboard 那样固定在底栏，只是里面的内容带点动画）。规则和 Windows 端一致：
 *
 * - 打字时条子宽度固定、位置不动，右侧按钮收成一条细边，把位置让给候选；停手 [HARDWARE_TOOLS_RETURN_MS] 后放回来。
 *   字与字之间候选会短暂为空、上屏后又出联想，不能让按钮跟着每个字进进出出。
 * - 长句只往右加宽：同一次输入里候选卡、拼音格只长不缩，左边不动。
 * - 「避开输入区域」只上下挪，不横着跳；候选卡的横向位置在一次输入里定在开始打字的地方。
 * - 挡住正在打的字时，条子和候选在 [HARDWARE_OVERLAP_FADE_MS] 内一起淡到 [HARDWARE_OVERLAP_ALPHA]，不挡了再恢复。
 */
internal const val HARDWARE_TOOLS_RETURN_MS = 1200L

/** 挡住正在打的字时的不透明度（40% 透明）。 */
internal const val HARDWARE_OVERLAP_ALPHA = 0.6f

internal const val HARDWARE_OVERLAP_FADE_MS = 220

/** 贴底时拼音格最多占候选长条的这么多。 */
internal const val HARDWARE_PREEDIT_SLOT_FRACTION = 0.35f

/**
 * 只长不缩的宽度：按 [stepPx] 一档一档长，最宽 [maxPx]。
 * 一次输入里多打一个字母，候选不跟着往右挪；长到一档才挪一次。[stepPx] 为 0 时不分档。
 */
internal fun hardwareGrowOnlyWidth(current: Int, natural: Int, stepPx: Int, maxPx: Int): Int {
    if (maxPx <= 0) return 0
    val stepped = if (stepPx <= 0) natural else ((natural + stepPx - 1) / stepPx) * stepPx
    return maxOf(current, stepped).coerceIn(0, maxPx)
}

/**
 * 正在打字的那一行（宿主内坐标）：知道输入框就取输入框左右边到光标这一行，不知道就取光标左右各 [padPx]。
 * 拼音直接写在输入框里时，正在打的字在光标左边，光一个光标框不够。
 */
internal fun hardwareTypingLine(caret: HardwareCandidateExclusion?, editor: HardwareCandidateExclusion?, padPx: Int): HardwareCandidateExclusion? {
    if (caret == null || caret.bottom <= caret.top) return null
    val box = editor?.takeIf { it.right > it.left && it.left <= caret.left && caret.right <= it.right }
    return HardwareCandidateExclusion(box?.left ?: (caret.left - padPx), caret.top, box?.right ?: (caret.right + padPx), caret.bottom)
}

internal fun HardwareCandidateExclusion.overlaps(other: HardwareCandidateExclusion?): Boolean =
    other != null && left < other.right && other.left < right && top < other.bottom && other.top < bottom &&
        right > left && bottom > top

/** 屏幕坐标的光标/输入框换成宿主内坐标。 */
internal fun HardwareCursorAnchor.inHost(originX: Float, originY: Float): HardwareCandidateExclusion? {
    if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
    return HardwareCandidateExclusion(
        kotlin.math.floor(left - originX).toInt(), kotlin.math.floor(top - originY).toInt(),
        kotlin.math.ceil(right - originX).toInt(), kotlin.math.ceil(bottom - originY).toInt())
}

/**
 * 一次输入里候选卡的横向位置定在开始打字时的光标处，纵向跟着光标换行走（换行了还得躲开新的一行）。
 * [start] 是这次输入开始时的光标，没开始打字时传 null，原样跟光标。
 */
internal fun hardwareSteadyAnchor(live: HardwareCursorAnchor?, start: HardwareCursorAnchor?): HardwareCursorAnchor? =
    if (live == null || start == null) live else HardwareCursorAnchor(start.left, live.top, start.right, live.bottom)

internal data class HardwarePlacementMemory(
    val position: HardwareCandidatePosition,
    val line: HardwareCandidateExclusion,
)

/**
 * 同一轮组字输入内的候选卡跨帧位置稳定层（#916）：
 * 若光标仍处于上次接受位置对应的同一行（行中心偏移未达半个行高），且上一帧位置在当前卡片尺寸下仍满足视口边距、
 * 与当前输入行及工具条至少保留 [minGapPx]（空间滞回，小于初次定位的默认间距），则继续沿用上一帧合法位置，
 * 避免临界区 1~2px 光标或卡片高度微扰触发上下翻跳。真实换行、越界或工具条遮挡时立即释放旧位置。
 */
internal fun steadyHardwarePlacement(
    preferred: HardwareCandidatePosition,
    previous: HardwarePlacementMemory?,
    line: HardwareCandidateExclusion,
    toolbar: HardwareCandidateExclusion?,
    viewWidth: Int,
    viewHeight: Int,
    cardWidth: Int,
    cardHeight: Int,
    marginPx: Int,
    minGapPx: Int,
): HardwarePlacementMemory {
    val next = HardwarePlacementMemory(preferred, line)
    val old = previous ?: return next
    val oldHeight = old.line.bottom - old.line.top
    val newHeight = line.bottom - line.top
    if (oldHeight <= 0 || newHeight <= 0) return next

    // 使用两倍中心坐标避免浮点误差；行中心偏移达到半个行高时视为真实换行或滚动，重新定位。
    val centerDelta = kotlin.math.abs(
        (line.top + line.bottom) - (old.line.top + old.line.bottom)
    )
    if (centerDelta >= minOf(oldHeight, newHeight)) {
        return next
    }

    val p = old.position
    fun fits(at: Int, size: Int, extent: Int): Boolean {
        if (size <= 0 || size > extent) return false
        val margin = marginPx.coerceIn(0, (extent - size) / 2)
        return at >= margin && at <= extent - size - margin
    }
    if (!fits(p.x, cardWidth, viewWidth) || !fits(p.y, cardHeight, viewHeight)) {
        return next
    }

    val g = minGapPx.coerceAtLeast(0)
    val padded = HardwareCandidateExclusion(
        p.x - g,
        p.y - g,
        p.x + cardWidth + g,
        p.y + cardHeight + g,
    )
    if (padded.overlaps(line) || padded.overlaps(toolbar)) {
        return next
    }
    return old
}

/**
 * 分屏时候选卡不越出正在打字的应用：卡片放得进输入框的横向范围就左右挪进去，不盖到旁边的应用上
 * （他 12-16：Obsidian 和聊天应用分屏，联想卡伸到右半屏的另一个应用上；Gboard 的卡片停在自己这半屏）。
 * 输入框比卡片还窄（小搜索框）时不挪，照原来的位置。[editor] 为宿主内坐标，null 时不挪。
 */
internal fun hardwareCardInsideEditorColumn(x: Int, cardWidth: Int, editor: HardwareCandidateExclusion?): Int {
    if (editor == null || cardWidth <= 0 || editor.right - editor.left < cardWidth) return x
    return x.coerceIn(editor.left, editor.right - cardWidth)
}
