package com.kingzcheung.xime.ui.keyboard

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 防回归（12-14 平板关单手占满整宽）：进单手的每个入口都记「开单手前的样子」，关单手的每个出口都回到它，
 * 不许哪个出口自己写死整宽。新加单手入口/出口时走 SettingsPreferences.saveOneHandedReturn / takeOneHandedReturn。
 */
class OneHandedReturnGuardTest {
    private fun source(path: String): String {
        val candidates = listOf(File(path), File("app/$path"))
        return candidates.first { it.isFile }.readText()
    }

    private fun body(text: String, signature: String): String {
        val start = text.indexOf(signature)
        assertTrue("找不到 $signature", start >= 0)
        val open = text.indexOf('{', start)
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(open, i + 1)
            }
        }
        error("$signature 没有闭合")
    }

    @Test fun everyOneHandedEntryRecordsAndEveryExitRestores() {
        val service = source("src/main/java/com/kingzcheung/xime/service/XimeInputMethodService.kt")
        val enter = body(service, "internal fun toggleOneHandedMode()")
        assertTrue("菜单开单手要记开之前的样子", "saveOneHandedReturn" in enter)
        val exit = body(service, "internal fun expandOneHandedToFullWidth()")
        assertTrue("侧栏/菜单关单手要回到开之前的样子", "takeOneHandedReturn" in exit)
        assertTrue("调节确认成单手要记开之前的样子", "saveOneHandedReturn(this@XimeInputMethodService, screenIsLandscape" in service)
        assertTrue("调节面板「单手」按钮关单手要拿到回去的样子", "returnTo = resizeEntryOneHandedReturn(" in service)
        assertFalse("不许回到只按横竖屏存、不带分体悬浮的旧记录写法",
            Regex("""savePreOneHandedGeometry|consumePreOneHandedGeometry""").containsMatchIn(service))

        val panel = source("src/main/java/com/kingzcheung/xime/ui/keyboard/OneHandedKeyboard.kt")
        val toggle = body(panel, "internal fun oneHandedResizeToggleRect(")
        assertFalse("面板「单手」关掉时不许写死整宽", "copy(left = 0f, right = hostWidthPx)" in toggle)
        assertTrue("oneHandedReturnFixedGeometry" in toggle)
    }
}
