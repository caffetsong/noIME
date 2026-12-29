package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.keyboard.ToolbarButton

/**
 * 物理键盘浮条上的工具按钮（12-14 查重复实现）：就是屏幕键盘工具栏那张按钮表 [ToolbarButton] 里的几个，
 * 名字、图标都从那张表来，不另写一套。浮条按这里的顺序放；每个按钮在「物理键盘 › 工具栏按钮」有一个开关，
 * 存的键（[key]，hardware_ 前缀下）和默认开关（[defaultOn]）跟以前一样。
 *
 * 不在这张表里的：语言键、展开屏幕键盘（一直在）、中英文标点（°，/ .,，屏幕工具栏没有这个按钮）、自定义快捷符号。
 */
internal enum class HardwareToolbarButton(
    val button: ToolbarButton,
    val key: String,
    val defaultOn: Boolean,
    /** 浮条上这个按钮的测试标签（沿用以前的名字）。 */
    val tag: String,
) {
    EMOJI(ToolbarButton.EMOJI, "toolbar_emoji", true, "hardware-toolbar-emoji"),
    CLIPBOARD(ToolbarButton.CLIPBOARD, "toolbar_clipboard", true, "hardware-toolbar-clipboard"),
    VOICE(ToolbarButton.VOICE, "toolbar_voice", true, "hardware-toolbar-voice"),
    HANDWRITING(ToolbarButton.HANDWRITING_LOOKUP, "toolbar_handwriting", true, "hardware-toolbar-handwriting"),
    SETTINGS(ToolbarButton.SETTINGS, "toolbar_settings", false, "hardware-toolbar-settings"),
}

/** 浮条这次要放的工具按钮和点了做什么（开关关掉的、这会儿用不了的给 null，不放）。顺序按 [HardwareToolbarButton]。 */
internal fun hardwareToolbarButtons(actions: Map<HardwareToolbarButton, (() -> Unit)?>): List<Pair<HardwareToolbarButton, () -> Unit>> =
    HardwareToolbarButton.entries.mapNotNull { item -> actions[item]?.let { item to it } }
