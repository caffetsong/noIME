package com.kingzcheung.xime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 工具栏按住的规矩（12-14 他：「我之前不是长按是拖动顺序吗 长按3秒 怎么现在变成弹出菜单了」）：
 * 内置按钮按住不弹任何列表，只会按满两秒进拖动排序；只有插件自己要了列表的（翻译，他 11-14 要的）才弹。
 */
class ToolbarHoldTest {
    @Test fun noBuiltinButtonOpensAListOnHold() {
        val opening = ToolbarButton.entries.filter { ToolbarButtonItem.Builtin(it).holdOpensList() }
        assertTrue("内置按钮按住只拖动排序，不弹列表：$opening", opening.isEmpty())
        assertFalse(ToolbarButtonItem.Blank("blank_1").holdOpensList())
    }

    @Test fun onlyPanelPluginsOpenTheirList() {
        assertTrue(ToolbarButtonItem.Plugin("p", "翻译", null, "translate", "open_panel").holdOpensList())
        assertFalse(ToolbarButtonItem.Plugin("p", "别的", null, "x", "run").holdOpensList())
    }

    /**
     * 工具栏上按住弹的列表只在一个地方造，而且只给 holdOpensList 放行的按钮（防止以后又给内置按钮挂上长按列表）。
     * 真要给内置按钮加第二功能：放菜单格子长按或按钮自己的面板里，先问他。
     */
    @Test fun pressMenusAreOnlyBuiltForButtonsThatMayOpenOne() {
        val root = File("src/main/java/com/kingzcheung/xime")
        val makers = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> file.readLines().mapIndexedNotNull { i, line ->
                if (Regex("""\bToolbarPressMenu\(\s*load\s*=""").containsMatchIn(line.substringBefore("//")))
                    "${file.relativeTo(root).invariantSeparatorsPath}:${i + 1}" to file.readLines() else null
            } }.toList()
        assertEquals("ToolbarPressMenu 只在 KeyboardView 造一处：${makers.map { it.first }}", 1, makers.size)
        val (where, lines) = makers.single()
        assertTrue(where, where.startsWith("ui/keyboard/KeyboardView.kt:"))
        val line = where.substringAfterLast(':').toInt()
        val context = lines.subList((line - 4).coerceAtLeast(0), line).joinToString("\n") { it.substringBefore("//") }
        assertTrue("造 ToolbarPressMenu 前要先过 holdOpensList()：\n$context", "holdOpensList()" in context)
    }
}
