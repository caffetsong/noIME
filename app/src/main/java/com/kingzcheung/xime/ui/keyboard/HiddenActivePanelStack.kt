package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.keyboard.ToolbarButtonItem

/**
 * 带有独立面板或独立输入模式浮层的工具按钮。
 * 普通状态开关（声音、无痕、玻璃、深色模式、简繁、全角、滑行等）不在此列。
 */
internal val DEDICATED_PANEL_TOOLBAR_BUTTONS: Set<ToolbarButton> = setOf(
    ToolbarButton.HANDWRITING_LOOKUP,
    ToolbarButton.EMOJI,
    ToolbarButton.CLIPBOARD,
    ToolbarButton.PHRASES,
    ToolbarButton.OCR,
    ToolbarButton.SYMBOL,
    ToolbarButton.SCHEMA,
    ToolbarButton.EDIT,
    ToolbarButton.VOICE,
)

/** 该工具是否对应一个可独立开启/关闭的面板或输入模式浮层。 */
internal fun ToolbarButtonItem.hasDedicatedPanel(): Boolean = when (this) {
    is ToolbarButtonItem.Builtin -> button in DEDICATED_PANEL_TOOLBAR_BUTTONS
    is ToolbarButtonItem.Plugin -> action == "open_panel"
    is ToolbarButtonItem.Blank -> false
}

/**
 * 追踪被隐藏在工具栏之外（放在菜单或不使用）的独立面板工具的触发顺序：
 * - 仍处于开启状态的保留原有先后顺序；
 * - 新开启的追加到末尾（最顶层）；
 * - 已关闭或已放回可见工具栏的立即移除。
 * 返回顺序为从底到顶（最早触发在前，最新触发在末 / 叠层最上方）。
 */
internal class HiddenActivePanelTracker {
    private val order = ArrayList<String>()

    fun sync(activeHiddenIds: Set<String>): List<String> {
        order.removeAll { it !in activeHiddenIds }
        for (id in activeHiddenIds) {
            if (id !in order) order += id
        }
        return order.toList()
    }
}
