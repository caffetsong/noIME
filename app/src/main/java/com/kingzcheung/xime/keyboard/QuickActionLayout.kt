package com.kingzcheung.xime.keyboard

/**
 * 工具栏、菜单和键盘底部按钮栏共用一组快捷入口：同一入口最多出现在一处，其余为“未使用”。
 * 工具栏沿用旧的已保存顺序；“设置”不能被移出，否则用户无法回到设置页。
 * [bottom]：键盘下方那排按钮（用户 12-01，开关「键盘底部按钮」，默认关、默认空）。
 */
data class QuickActionLayout(val toolbar: List<String>, val menu: List<String>, val bottom: List<String> = emptyList()) {
    /**
     * 排列编辑器中的单一列表：分隔条之间即所在区域，拖过分隔条就换区。
     * [withBottom]：开着底部按钮栏时多一个「底部按钮栏」区，夹在菜单和不使用之间。
     */
    fun editorOrder(available: List<String>, withBottom: Boolean = false): List<String> {
        val unused = available.filter { it !in toolbar && it !in menu && it !in bottom }
        return if (withBottom) toolbar + MENU_DIVIDER + menu + BOTTOM_DIVIDER + bottom + UNUSED_DIVIDER + unused
            else toolbar + MENU_DIVIDER + menu + UNUSED_DIVIDER + unused
    }

    companion object {
        const val MENU_DIVIDER = "#menu"
        const val BOTTOM_DIVIDER = "#bottom"
        const val UNUSED_DIVIDER = "#unused"
        val PINNED = ToolbarButton.SETTINGS.id
        /** 2026-10-31 起默认在菜单里的开关；已保存的菜单由 SettingsPreferences 插入一次。 */
        val MENU_TOGGLES_1031 = listOf(ToolbarButton.FLOATING, ToolbarButton.TRADITIONAL)

        fun normalize(toolbar: List<String>, menu: List<String>, bottom: List<String> = emptyList()): QuickActionLayout {
            // 旧版“固定内容”并入剪贴板：工具栏和菜单都按同一规则改写。
            val bar = ToolbarButton.normalizeIds(toolbar.filter { !it.startsWith("#") })
            // 底部按钮栏排在菜单前面认：插件按钮、新开关「插进菜单一次」时，已经在底部的不会在菜单里再出现一次。
            val row = ToolbarButton.normalizeIds(bottom.filter { !it.startsWith("#") }).filter { it !in bar }
            val rest = ToolbarButton.normalizeIds(menu.filter { !it.startsWith("#") }).filter { it !in bar && it !in row }
            // 「设置」放在底部按钮栏也算能进：底部那排显示不出来时它会回到菜单里（[menuWithBottom]）。
            val reachable = PINNED in bar || PINNED in rest || PINNED in row
            return QuickActionLayout(bar, if (reachable) rest else rest + PINNED, row)
        }

        /**
         * 底部按钮栏开着、这时却显示不出来（横屏、悬浮、分屏后高度不够）：那几个按钮放到菜单「排列」前面，不会找不到。
         * 空位不跟过去。
         */
        fun menuWithBottom(menu: List<String>, bottom: List<String>): List<String> {
            val extra = bottom.filter { it !in menu && !ToolbarBlanks.isBlank(it) }
            if (extra.isEmpty()) return menu
            val at = menu.indexOf(ToolbarButton.ARRANGE.id).takeIf { it >= 0 } ?: menu.size
            return menu.take(at) + extra + menu.drop(at)
        }

        /**
         * 第一次打开底部按钮栏、里面还是空的时候先放的几个（照他发的截图：截图识字、常用语、编辑、剪贴板；再往后是符号、表情）。
         * 已在工具栏上的不抢，放进来的从菜单里拿走（[normalize] 底部优先）。
         */
        val BOTTOM_SEED = listOf(ToolbarButton.OCR, ToolbarButton.PHRASES, ToolbarButton.EDIT, ToolbarButton.CLIPBOARD,
            ToolbarButton.SYMBOL, ToolbarButton.EMOJI)
        const val BOTTOM_SEED_COUNT = 4

        fun seedBottom(toolbar: List<String>): List<String> =
            BOTTOM_SEED.map { it.id }.filter { it !in toolbar }.take(BOTTOM_SEED_COUNT)

        /** 关掉底部按钮栏：那几个按钮放回菜单「排列」前面（空位丢掉），底部清空。 */
        fun withoutBottom(layout: QuickActionLayout): QuickActionLayout =
            normalize(layout.toolbar, menuWithBottom(layout.menu, layout.bottom))

        /** 未保存过菜单时使用默认菜单，但不重复已放在工具栏上的入口；布局手势开关放在“排列”之前。 */
        fun defaultMenu(toolbar: List<String>): List<String> {
            val base = (ToolbarButton.DEFAULT_MENU - ToolbarButton.ARRANGE).toMutableList()
            // 悬浮、简繁两个开关也默认放进菜单，紧跟全角/半角（用户 2026-10-31）；简繁只在拼音、双拼、仓颉键盘出现。
            base.addAll(base.indexOf(ToolbarButton.FULL_SHAPE) + 1, MENU_TOGGLES_1031)
            // 单手模式紧跟悬浮（用户 12-12：手动入口加回来，开启时回到上次调好的单手尺寸）。
            base.add(base.indexOf(ToolbarButton.FLOATING) + 1, ToolbarButton.ONE_HANDED)
            // 深色模式紧跟玻璃（用户 12-08：免得每次都进设置里找），默认就在菜单第一页。
            base.add(base.indexOf(ToolbarButton.GLASS) + 1, ToolbarButton.DAY_NIGHT)
            return (base + ToolbarButton.LAYOUT_GESTURES + ToolbarButton.ARRANGE).map { it.id }.filter { it !in toolbar }
        }

        /**
         * 排列页只列当前键盘会出现的入口；保存时把没列出的（[hidden]，属于别的键盘）按原来的区和位置放回，
         * 不能因为这次没显示就从工具栏／菜单里删掉。
         */
        fun restoreHidden(edited: QuickActionLayout, original: QuickActionLayout, hidden: Set<String>): QuickActionLayout {
            fun merge(section: List<String>, originalSection: List<String>): List<String> {
                val result = section.filterNot { it in hidden }.toMutableList()
                originalSection.forEachIndexed { index, id ->
                    if (id in hidden) result.add(index.coerceAtMost(result.size), id)
                }
                return result
            }
            return normalize(merge(edited.toolbar, original.toolbar), merge(edited.menu, original.menu),
                merge(edited.bottom, original.bottom))
        }

        /**
         * 刚启用的插件按钮（[fresh]）放进菜单「排列」前面；已在工具栏或菜单里的不动。
         * 以前启用插件后按钮落在「不使用」，键盘上找不到（用户 2026-11-02）。
         */
        fun withPluginButtons(toolbar: List<String>, menu: List<String>, fresh: List<String>): List<String> {
            val result = menu.toMutableList()
            fresh.filter { it.isNotEmpty() && it !in toolbar && it !in result }.forEach { id ->
                val at = result.indexOf(ToolbarButton.ARRANGE.id).takeIf { it >= 0 } ?: result.size
                result.add(at, id)
            }
            return result
        }

        fun fromEditorOrder(order: List<String>): QuickActionLayout {
            // 分隔条本身不可拖动，但列表重排后仍可能先后颠倒；按位置分区：每项归它上面最近的那个分隔条，保证每项只归一处。
            val dividers = listOf(MENU_DIVIDER, BOTTOM_DIVIDER, UNUSED_DIVIDER)
                .mapNotNull { name -> order.indexOf(name).takeIf { it >= 0 }?.let { it to name } }
                .sortedBy { it.first }
            val toolbar = order.subList(0, dividers.firstOrNull()?.first ?: order.size)
            fun section(name: String): List<String> {
                val at = dividers.indexOfFirst { it.second == name }.takeIf { it >= 0 } ?: return emptyList()
                return order.subList(dividers[at].first + 1, dividers.getOrNull(at + 1)?.first ?: order.size)
            }
            return normalize(toolbar, section(MENU_DIVIDER), section(BOTTOM_DIVIDER))
        }
    }
}
