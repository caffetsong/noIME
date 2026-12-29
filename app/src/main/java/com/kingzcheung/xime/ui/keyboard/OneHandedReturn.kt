package com.kingzcheung.xime.ui.keyboard

/**
 * 开单手前键盘的样子（他 12-14「关掉单手模式后比例会占满整个屏幕宽度……回复原来或者默认即可」）：
 * 固定键盘的宽度、偏移（0 宽 = 铺满），以及当时是不是分体、是不是悬浮。菜单「单手模式」、侧栏 ⤢、
 * 调节面板「单手」三个入口进单手时都记这一份，关单手时都回到它；没记过就回默认（固定、铺满、居中），
 * 分体、悬浮保持不动。按横竖屏、按屏（最短边）分开存，折叠屏外屏的记录不带到内屏。
 */
internal data class OneHandedReturn(
    val widthDp: Int,
    val offsetXDp: Int,
    val split: Boolean = false,
    val floating: Boolean = false,
) {
    companion object {
        val DEFAULT = OneHandedReturn(0, 0)
    }
}

/**
 * 固定键盘（存着的宽度 [savedWidthDp]、偏移 [offsetXDp]）在宽 [hostWidthDp] 的窗口里是不是单手停靠：
 * 是就返回卡片宽度，否则 null。菜单开关、侧栏、调节确认、关单手回到哪，都用这一条判断。
 */
internal fun oneHandedDockedWidth(
    hostWidthDp: Int,
    savedWidthDp: Int,
    offsetXDp: Int,
    fold: KeyboardFold? = KeyboardFoldState.fold,
): Int? {
    if (hostWidthDp <= 0) return null
    val w = resolvedFixedKeyboardWidth(hostWidthDp, savedWidthDp)
    val travel = ((hostWidthDp - w) / 2f).coerceAtLeast(0f)
    val cardLeft = travel + offsetXDp.toFloat().coerceIn(-travel, travel)
    val mode = resolveOneHandedSideState(hostWidthDp.toFloat(), cardLeft, cardLeft + w, fold = fold).mode
    return w.takeIf { mode != OneHandedEmptySideMode.NONE }
}

/**
 * 关单手回到哪：进单手那一刻的样子 [entry] 本身不是单手就用它；本来已是单手（从单手进的调节面板）就用记着的 [saved]；
 * 都没有就用默认 [OneHandedReturn.DEFAULT]。
 */
internal fun resolveOneHandedReturn(
    entry: OneHandedReturn?,
    entryWasOneHanded: Boolean,
    saved: OneHandedReturn?,
): OneHandedReturn = entry?.takeUnless { entryWasOneHanded } ?: saved ?: OneHandedReturn.DEFAULT

/**
 * 关单手时固定键盘写回的 `(宽度, 偏移)`：照 [target] 回去，宽度夹在本窗口范围里；
 * 记录在这个窗口里仍算单手停靠（窗口变了、旧记录不对）时改成同宽居中，保证关了就不再是单手。
 */
internal fun oneHandedReturnFixedGeometry(
    hostWidthDp: Int,
    target: OneHandedReturn,
    fold: KeyboardFold? = KeyboardFoldState.fold,
): Pair<Int, Int> {
    if (target.widthDp <= 0) return 0 to 0
    if (oneHandedDockedWidth(hostWidthDp, target.widthDp, target.offsetXDp, fold) == null) {
        return target.widthDp to target.offsetXDp
    }
    return target.widthDp to 0
}
