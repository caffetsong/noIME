package com.kingzcheung.xime.ui.keyboard

/**
 * 全屏手写面板当时占的槽位：面板的工具栏要放在平时键盘的顶边，上面留着全屏手写区。
 *
 * 手写已移除，产品里不再产生这个对象（[KeyboardView] 里恒为 null），只留下类型让既有分支照常判空。
 */
internal data class HandwritingOverlaySlot(
    val heightDp: Float,
    val offsetXDp: Float,
    val widthDp: Float,
)
