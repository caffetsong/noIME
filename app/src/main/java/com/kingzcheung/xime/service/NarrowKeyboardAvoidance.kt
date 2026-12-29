package com.kingzcheung.xime.service

/**
 * 固定键盘比窗口窄（两侧露出后面的应用）时，输入框整个落在卡片左边或右边，键盘就没盖住它。
 *
 * 输入法只能向系统报一条顶线（contentTopInsets / visibleTopInsets），报不了左右范围；系统和小窗管理按这条线
 * 把整屏宽度都当成被键盘盖住，旁边的小窗也会被推上去。输入框在卡片旁边时，按悬浮键盘的方式报「不占地方」；
 * 输入框和卡片左右有重叠（包括整屏宽度的输入框）、卡片铺满宽度或开了「填满留空处」时照旧避让。
 * 坐标都是键盘窗口里的横坐标。
 */
internal fun narrowKeyboardLeavesEditorUncovered(
    cardLeft: Int,
    cardRight: Int,
    windowWidth: Int,
    sidesFilled: Boolean,
    editorLeft: Float,
    editorRight: Float,
): Boolean {
    if (sidesFilled || cardRight - cardLeft >= windowWidth) return false
    if (!editorLeft.isFinite() || !editorRight.isFinite() || editorRight <= editorLeft) return false
    return editorRight <= cardLeft || editorLeft >= cardRight
}

/** 键盘窗口左右两边不算键盘的宽度（窗口坐标，像素）。 */
internal data class ImeSideInsets(val left: Int, val right: Int) {
    companion object {
        val NONE = ImeSideInsets(0, 0)
    }
}

/**
 * 窄固定键盘：键盘窗口是整屏宽，卡片只占其中横向一段。
 *
 * 系统按「键盘窗口框 − 输入法报的内边距」算键盘范围，四条边都算（AOSP DisplayPolicy.getImeSourceFrameProvider:
 * `inOutFrame.inset(mGivenContentInsets)`），再跟每个应用窗口求交集，横向不相交的窗口不让键盘
 * （InsetsSource.calculateInsets）。InputMethodService 只报顶线、左右一直是 0，键盘范围就是整屏宽：
 * 平板分屏时键盘在右边应用下面，左边的应用（12-14 截图里是字幕页）也被当成被盖住，整页往上抬。
 *
 * 这里给出左右两边要让出去的宽度，键盘范围只剩 [coveredLeft]..[coveredRight] 那一段：
 * 横向跟它有重叠的窗口照旧让键盘，旁边的窗口不动。铺满宽度、「填满留空处」/单手侧栏（整宽都是键盘的）
 * 或范围不对时不让，跟以前一样。
 */
internal fun imeSideInsets(windowWidth: Int, coveredLeft: Int, coveredRight: Int, sidesFilled: Boolean): ImeSideInsets {
    if (sidesFilled || windowWidth <= 0 || coveredRight <= coveredLeft) return ImeSideInsets.NONE
    val left = coveredLeft.coerceIn(0, windowWidth)
    val right = (windowWidth - coveredRight).coerceIn(0, windowWidth)
    if (left + right >= windowWidth) return ImeSideInsets.NONE
    return ImeSideInsets(left, right)
}
