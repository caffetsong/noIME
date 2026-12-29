package com.kingzcheung.xime.ui.keyboard

internal const val HARDWARE_CAPSULE_PADDING_DP = 4
internal const val HARDWARE_CAPSULE_HANDLE_DP = 24
internal const val HARDWARE_CAPSULE_BUTTON_DP = 40
internal const val HARDWARE_CAPSULE_TOGGLE_DP = 36
internal const val HARDWARE_CAPSULE_THICKNESS_DP = HARDWARE_CAPSULE_BUTTON_DP + HARDWARE_CAPSULE_PADDING_DP * 2

/**
 * 横着的整条浮窗（竖着贴边时是高）有多长：拖动把手、展开键盘、语言键之外放 [auxiliaryCount] 个按钮。
 * 表情、剪贴板两个时 232（原来的长度），每多一个（语音、手写）加 40，少一个减 48。纯函数，电脑上能测。
 */
internal fun hardwareToolbarFullLengthDp(auxiliaryCount: Int): Int =
    if (auxiliaryCount <= 2) 136 + 48 * auxiliaryCount.coerceAtLeast(0) else 232 + 40 * (auxiliaryCount - 2)

/** 自定义快捷符号按钮在横条中的宽度（dp）：单字/双角符号 36dp，多字符按字宽递增并封顶 64dp。 */
internal fun hardwareToolbarSymbolWidthDp(symbol: String): Int {
    val units = symbol.codePoints().count().toInt().coerceAtLeast(1)
    return (36 + (units - 1) * 7).coerceIn(36, 64)
}

/**
 * 对齐 Windows 版浮窗的紧凑胶囊总长（dp，竖贴边时为总高）：
 * - 常驻：把手（24dp）+ 展开屏幕键盘（40dp）+ 语言键（40dp）+ 两端内边距（8dp）= 112dp；
 * - 有可展开项时末尾带 `⋯` / `‹` 切换键（36dp），默认收起态仅 148dp；
 * - 展开后放入已启用的功能按钮（每个 40dp）与全部自定义快捷符号。
 */
internal fun hardwareToolbarCapsuleLengthDp(
    expanded: Boolean,
    expandableActionCount: Int,
    customSymbols: List<String> = emptyList(),
    symbolsInCollapsed: Boolean = false,
    hasToggle: Boolean = expandableActionCount > 0 || (customSymbols.isNotEmpty() && !symbolsInCollapsed),
    hasHandle: Boolean = true,
    vertical: Boolean = false,
): Int {
    val safeActions = expandableActionCount.coerceAtLeast(0)
    val base = (if (hasHandle) HARDWARE_CAPSULE_HANDLE_DP else 0) +
        HARDWARE_CAPSULE_BUTTON_DP * 2 +
        HARDWARE_CAPSULE_PADDING_DP * 2 +
        (if (hasToggle) HARDWARE_CAPSULE_TOGGLE_DP else 0)
    fun symbolsSpan(list: List<String>): Int = if (vertical) {
        list.size * HARDWARE_CAPSULE_TOGGLE_DP
    } else {
        list.sumOf(::hardwareToolbarSymbolWidthDp)
    }
    return if (expanded) {
        base + safeActions * HARDWARE_CAPSULE_BUTTON_DP + symbolsSpan(customSymbols)
    } else {
        base + if (symbolsInCollapsed) symbolsSpan(customSymbols) else 0
    }
}
