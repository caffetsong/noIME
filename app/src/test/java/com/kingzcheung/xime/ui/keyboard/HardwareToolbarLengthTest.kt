package com.kingzcheung.xime.ui.keyboard

import org.junit.Test

class HardwareToolbarLengthTest {
    @Test
    fun fullToolbarLengthFollowsItsButtons() {
        // 表情、剪贴板：原来的 232；加语音：原来的 272；再加手写 312。
        org.junit.Assert.assertEquals(232, hardwareToolbarFullLengthDp(2))
        org.junit.Assert.assertEquals(272, hardwareToolbarFullLengthDp(3))
        org.junit.Assert.assertEquals(312, hardwareToolbarFullLengthDp(4))
        // 在「浮窗按钮」里关掉几个：每少一个短 48，全关掉只剩把手、展开键盘、语言键。
        org.junit.Assert.assertEquals(184, hardwareToolbarFullLengthDp(1))
        org.junit.Assert.assertEquals(136, hardwareToolbarFullLengthDp(0))
    }

    @Test
    fun windowsStyleCapsuleIsShorterWhenCollapsedAndGrowsWithCustomSymbols() {
        // 默认收起态：把手 24 + 键盘 40 + 语言 40 + ⋯ 36 + 内边距 8 = 148dp（远短于原 312dp）。
        val collapsed = hardwareToolbarCapsuleLengthDp(
            expanded = false,
            expandableActionCount = 5,
            customSymbols = listOf("、", "「」"),
            symbolsInCollapsed = false,
        )
        org.junit.Assert.assertEquals(148, collapsed)
        // 展开态包含 5 个功能按钮（200dp）+ 自定义符号（「、」36dp + 「「」」43dp = 79dp）= 427dp。
        val expanded = hardwareToolbarCapsuleLengthDp(
            expanded = true,
            expandableActionCount = 5,
            customSymbols = listOf("、", "「」"),
            symbolsInCollapsed = false,
        )
        org.junit.Assert.assertEquals(427, expanded)
        org.junit.Assert.assertTrue(collapsed < expanded / 2)
        // 开启「收起时保留自定义符号」时，收起态也包含自定义符号宽度。
        val collapsedWithPinnedSymbols = hardwareToolbarCapsuleLengthDp(
            expanded = false,
            expandableActionCount = 5,
            customSymbols = listOf("、", "「」"),
            symbolsInCollapsed = true,
        )
        org.junit.Assert.assertEquals(148 + 36 + 43, collapsedWithPinnedSymbols)
    }
}
