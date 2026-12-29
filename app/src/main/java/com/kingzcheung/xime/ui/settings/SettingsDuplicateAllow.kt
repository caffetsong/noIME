package com.kingzcheung.xime.ui.settings

/**
 * 重复的例外表（他 12-14：「什么功能冗余 重复 查」）。NoDuplicateEntryGateTest 扫设置页、主代码、工具栏、物理键盘工具栏和插件。
 *
 * 按他 12-14 的设计原则第 4 条：多个入口调用同一个功能不算问题，不在这里管；要拦的是重复实现、配置冲突、状态不一致。
 * 撞上了正常做法是改掉（共用一份值、删旧实现、用同一个图标），不是往这里加。
 * 只有确实该这样的才写在这里并写清为什么；「待修」写明清单里哪一条。这里写的对不上代码了测试也会失败。
 */
internal object SettingsDuplicateAllow {
    /** 一个开关同时存两个值：「字段 + 字段」→ 理由。 */
    val doubleStores: Map<String, String> = mapOf(
        "strokeMergeZeroIntoEnter + t9MergeZeroIntoEnter" to
            "待修（12-14 重复清单）：「去掉 0 键，回车加高」一个开关存九键、笔画两份，按键技巧页只读九键那份；建议并成一个值",
    )

    /** 主代码里没人调用、只剩测试在用的界面函数：「文件 函数名」→ 理由。 */
    val uncalledComposables: Map<String, String> = mapOf(
        "ClipboardView.kt ClearClipboardConfirmOverlay" to "待删：旧的清空剪贴板确认层，只剩 LayoutGeometryGateTest 在量它，删时连那条一起删",
        "KeyboardLayout.kt CompactKeyboardRowWithConfig" to "待删：旧的紧凑键盘行，只剩单测在用",
        "CaptionPull.kt NewSegmentPull" to "待删：字幕重做前的「下拉开新段」，只剩单测在用",
        "CaptionScreen.kt StatusRow" to "待删：字幕重做前的状态行，只剩单测在用",
    )

    /** 工具栏按钮共用一个图标：图标 → 理由。 */
    val sharedToolbarIcons: Map<String, String> = mapOf(
        "Icons.TwoTone.SwipeRight" to "九键拂动只在九键、14 键滑选只在 14 键出现，排列页也只列当前键盘的，不会同时看到",
    )
}
