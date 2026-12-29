package com.kingzcheung.xime.keyboard

import com.kingzcheung.xime.plugin.core.api.PluginIcon

/**
 * 工具栏按钮统一模型：内置按钮与插件声明的按钮合并后的渲染/分发单元。
 *
 * 展示链路：插件声明（manifest.toolbarButtons）→ 插件启用（插件中心）→
 * 用户勾选（toolbar_buttons 偏好 + ToolbarCustomizeView）→ 显示。
 * 插件被禁用/卸载后，偏好中残留的按钮 id 匹配不到任何项 → 自动不显示。
 */
sealed class ToolbarButtonItem {
    abstract val id: String
    abstract val label: String

    data class Builtin(val button: ToolbarButton) : ToolbarButtonItem() {
        override val id: String get() = button.id
        override val label: String get() = button.label
    }

    data class Plugin(
        override val id: String,
        override val label: String,
        val icon: PluginIcon?,
        val pluginId: String,
        val action: String,
    ) : ToolbarButtonItem()

    /**
     * 占位空位（用户 12-01）：只占一格、什么都不画、点了没反应。工具栏只想放一个按钮又想靠边时，
     * 用几个空位把它挤到边上，不再做「靠左、居中、靠右」这类对齐选项。可以放好几个，id 见 [ToolbarBlanks]。
     */
    data class Blank(override val id: String) : ToolbarButtonItem() {
        override val label: String get() = ToolbarBlanks.LABEL
    }
}

/** 空位的 id：blank1…blank[MAX]。每个 id 只能放一处，所以要几个空位就用几个 id。 */
object ToolbarBlanks {
    const val LABEL = "空位"
    private const val PREFIX = "blank"
    /** 工具栏一屏放不下 12 格以上，够用了。 */
    const val MAX = 12
    val ALL_IDS: List<String> = (1..MAX).map { "$PREFIX$it" }

    fun isBlank(id: String): Boolean = id.startsWith(PREFIX) && id.removePrefix(PREFIX).toIntOrNull()?.let { it in 1..MAX } == true

    /** 排列页「不使用」里只列一个还没放出去的空位；放出去以后下一个顶上来，不会一下列出十几个一样的。 */
    fun nextFree(placed: Collection<String>): String? = ALL_IDS.firstOrNull { it !in placed }

    /** [ids] 里没放出去的空位只留 [placed] 之外的第一个。 */
    fun keepOneFree(ids: List<String>, placed: Collection<String>): List<String> {
        val free = nextFree(placed)
        return ids.filter { !isBlank(it) || it in placed || it == free }
    }
}

/**
 * 按 id 解析工具栏按钮：内置枚举查不到时，从已启用插件的按钮匹配。
 * 两层显示控制：只有启用插件声明的按钮（[pluginItems] 候选池）才能被命中。
 */
fun resolveToolbarButtonItem(
    id: String,
    pluginItems: List<ToolbarButtonItem.Plugin>,
): ToolbarButtonItem? =
    ToolbarButton.fromId(id)?.let { ToolbarButtonItem.Builtin(it) }
        ?: id.takeIf(ToolbarBlanks::isBlank)?.let { ToolbarButtonItem.Blank(it) }
        ?: pluginItems.find { it.id == id }

/**
 * 工具栏上按住这个按钮会不会弹列表（12-14）。
 *
 * 他 12-14：「我之前不是长按是拖动顺序吗 长按3秒 怎么现在变成弹出菜单了」。工具栏按钮按住的老规矩是按满两秒拖动排序
 * （待办「工具栏图标支持长按 2～3 秒后调整顺序，避免普通长按误触」）；12-08 合入的长按快捷选项（0b13dfa）他没点过头，撤掉。
 * 只有插件自己要了列表的按钮（翻译：按住选目标语言，他 11-14 要的）弹列表；内置按钮一律不弹，按住只会进拖动排序。
 * 内置按钮要第二功能，放到菜单格子里长按（进这一项的设置）或按钮自己打开的面板里，别再占工具栏的按住。
 */
fun ToolbarButtonItem.holdOpensList(): Boolean = this is ToolbarButtonItem.Plugin && action == "open_panel"
