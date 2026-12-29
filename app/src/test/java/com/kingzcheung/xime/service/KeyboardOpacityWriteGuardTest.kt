package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 守门：键盘透明度是用户设的值，只有「键盘调节」点确认才写；切固定/悬浮/分体、拖回底边、剪贴板搜索临时浮起都只读不写，
 * 也不在显示时塞一个写死的值（12-14：设 10% 切回固定被写回 100%）。
 * 新代码要写透明度，就得走 commitResizeOpacity，或在这里说明理由加进 allowed。
 */
class KeyboardOpacityWriteGuardTest {
    private val sourceRoot = File("src/main/java")
    private val settingsFile = "settings/SettingsPreferences.kt"
    private val serviceFile = "service/XimeInputMethodService.kt"
    private val overlayFile = "ui/keyboard/KeyboardResizeOverlay.kt"

    private fun kotlinFiles(): List<File> {
        assertTrue("run from app/: ${sourceRoot.absolutePath}", sourceRoot.isDirectory)
        return sourceRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun File.rel() = relativeTo(File(sourceRoot, "com/kingzcheung/xime")).invariantSeparatorsPath

    /** 从 `fun name(` 那行起，到同缩进的右花括号为止。 */
    private fun functionBody(lines: List<String>, name: String): IntRange {
        val start = lines.indexOfFirst { Regex("""\bfun $name\(""").containsMatchIn(it) }
        assertTrue("找不到 fun $name", start >= 0)
        val indent = lines[start].takeWhile { it == ' ' }
        val end = (start + 1 until lines.size).first { lines[it] == "$indent}" }
        return start..end
    }

    @Test fun onlyResizeConfirmWritesKeyboardOpacity() {
        val offenders = mutableListOf<String>()
        for (file in kotlinFiles()) {
            val rel = file.rel()
            if (rel == settingsFile) continue
            val lines = file.readLines()
            val allowed = if (rel == serviceFile) functionBody(lines, "commitResizeOpacity") else IntRange.EMPTY
            lines.forEachIndexed { i, line ->
                if ("setKeyboardOpacity(" in line && i !in allowed) offenders += "$rel:${i + 1}: ${line.trim()}"
            }
        }
        assertEquals("透明度只能在调节确认时写（commitResizeOpacity）", emptyList<String>(), offenders)
    }

    @Test fun keyboardReadsOpacityOfTheModeItShows() {
        // 单参数版按「存着的模式」读；键盘里显示的模式可能和存着的不同（调节预览、剪贴板搜索临时浮起），必须明说读哪种。
        val oneArg = Regex("""getKeyboardOpacity\(\s*[\w@.]+\s*\)""")
        val offenders = kotlinFiles().filter { it.rel() != settingsFile }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (oneArg.containsMatchIn(line)) "${file.rel()}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun modeSwitchNeverForcesAnOpacity() {
        val service = File(sourceRoot, "com/kingzcheung/xime/$serviceFile").readLines()
        val restore = functionBody(service, "restoreKeyboardDisplayMode")
        val forced = Regex("""(keyboardOpacity|opacity)\s*=\s*(if\b.*\s)?[01](\.0)?f\b""")
        val serviceHits = restore.filter { forced.containsMatchIn(service[it]) }.map { "$serviceFile:${it + 1}" }
        val overlay = File(sourceRoot, "com/kingzcheung/xime/$overlayFile").readLines()
        val switch = functionBody(overlay, "switchFloating")
        val overlayHits = switch.filter { "opacity" in overlay[it] }.map { "$overlayFile:${it + 1}" }
        assertEquals("切换固定/悬浮不许改透明度", emptyList<String>(), serviceHits + overlayHits)
    }
}
