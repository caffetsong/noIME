package com.kingzcheung.xime.ui.settings

import java.io.File

/**
 * 查重复（他 12-14：「什么功能冗余 重复 查」）。只读源码文字，不编译、不跑界面，新页面、新按钮、新插件不用登记就会被扫到。
 * [NoDuplicateEntryGateTest] 用它。
 *
 * 按他 12-14 的设计原则第 4 条：多个入口调用同一个功能不算问题；要拦的是重复实现、配置冲突、状态不一致。所以认的是：
 * - 一个开关同时存两个值（`.copy(a = it, b = it)`）：同一个意思存两份，迟早对不上；
 * - 没人调用的界面函数（@Composable）：换了新实现、旧的没删；
 * - 工具栏按钮（ToolbarButton）的编号、名字重复，或两个按钮共用一个图标；
 * - 别处画同一个按钮（物理键盘工具栏）用了另一个图标、插件按钮和内置按钮同名。
 */
internal object DuplicateEntryScanner {
    data class Write(val target: String, val file: String, val line: Int) {
        override fun toString() = "$file:$line $target"
    }
    data class Button(val name: String, val id: String, val label: String, val icon: String)
    data class Action(val icon: String, val label: String, val line: Int)

    /** 目录下所有 .kt：相对路径 → 源码。 */
    fun sources(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.relativeTo(dir).path to it.readText() }

    /** 键盘设置（KeyboardInputPreferences）的字段名：从数据类的构造参数里读。 */
    fun keyboardFields(source: String): Set<String> {
        val start = source.indexOf("data class KeyboardInputPreferences(")
        require(start >= 0) { "找不到 KeyboardInputPreferences" }
        val open = source.indexOf('(', start)
        val body = source.substring(open + 1, matching(source, open))
        return Regex("""(?m)^\s+val (\w+)\s*:""").findAll(body).map { it.groupValues[1] }.toSet()
    }

    /** 一处 `.copy(…)` 把同一个表达式同时写进两个以上键盘设置字段：返回「文件:行 → 字段们」。 */
    fun doubleStores(pages: Map<String, String>, keyboardFields: Set<String>): List<Write> {
        val out = mutableListOf<Write>()
        for ((file, s) in pages) for (m in Regex("""\.copy\(""").findAll(s)) {
            val open = m.range.last
            val close = runCatching { matching(s, open) }.getOrNull() ?: continue
            // 写死的值（一起关掉、一起清零）不算：那是一次改几项，不是一个意思存两份。
            val args = namedArgValues(s.substring(open + 1, close))
                .filter { it.first in keyboardFields && !LITERAL.matches(it.second) }
            args.groupBy({ it.second }, { it.first }).values.filter { it.size > 1 }.forEach { fields ->
                out += Write(fields.sorted().joinToString(" + "), file, lineOf(s, m.range.first))
            }
        }
        return out
    }

    /** 主代码里声明了、除声明外一次也没被提到的 @Composable 函数：「文件 函数名」。 */
    fun uncalledComposables(sources: Map<String, String>): List<String> {
        // 注释、字符串里提到的（「见 [Foo]」、例外表里的名字）不算调用。
        val all = sources.values.joinToString("\n") { codeOnly(it) }
        val counts = Regex("""\b[A-Za-z_]\w*\b""").findAll(all).groupingBy { it.value }.eachCount()
        val decl = Regex("""@Composable\s*(?:\n\s*)?(?:(?:internal|private|public)\s+)?fun\s+(?:[A-Za-z.<>]+\.)?([A-Z]\w*)\s*\(""")
        return sources.flatMap { (file, s) ->
            decl.findAll(s).map { it.groupValues[1] }.filter { (counts[it] ?: 0) <= 1 }.map { "${File(file).name} $it" }.toList()
        }
    }

    /** ToolbarButton 的每一项：`NAME("id", "名字", 图标)`。 */
    fun toolbarButtons(source: String): List<Button> =
        source.lines().mapNotNull { line ->
            Regex("""^[ \t]+([A-Z][A-Z_0-9]*)\("([a-z_0-9]+)",\s*"([^"]+)",\s*([^)]+)\)[,;]?\s*$""").find(line)
        }.map { Button(it.groupValues[1], it.groupValues[2], it.groupValues[3], it.groupValues[4].trim()) }

    /** 物理键盘工具栏上画的按钮：`HardwareToolbarAction(图标, "名字", …`。 */
    fun hardwareActions(source: String): List<Action> =
        Regex("""HardwareToolbarAction\(([^,]+),\s*"([^"]+)"""").findAll(source)
            .map { Action(it.groupValues[1].trim(), it.groupValues[2], lineOf(source, it.range.first)) }.toList()

    /** 物理键盘按钮表：`EMOJI(ToolbarButton.EMOJI, …` → 表里的名字 → 对应的工具栏按钮名。 */
    fun hardwareToolbarTable(source: String): Map<String, String> =
        Regex("""(?m)^\s+([A-Z][A-Z_0-9]*)\(ToolbarButton\.([A-Z][A-Z_0-9]*),""").findAll(source)
            .associate { it.groupValues[1] to it.groupValues[2] }

    /** 插件 manifest.yaml 里 toolbarButtons 的 label。 */
    fun pluginButtonLabels(manifest: String): List<String> {
        val block = manifest.substringAfter("toolbarButtons:", "").substringBefore("\n\n")
        return Regex("""label:\s*(.+)""").findAll(block).map { it.groupValues[1].trim().trim('"') }.toList()
    }

    /** 只留代码：去掉块注释、行注释和字符串内容（例外表、日志里写到的函数名不算调用；字符串里的网址也不会被当成注释）。 */
    private fun codeOnly(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            when {
                s.startsWith("\"\"\"", i) -> {
                    val end = s.indexOf("\"\"\"", i + 3).let { if (it < 0) s.length else it + 3 }
                    out.append("\"\""); i = end
                }
                s[i] == '"' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != '"' && s[j] != '\n') j += if (s[j] == '\\') 2 else 1
                    out.append("\"\""); i = minOf(j + 1, s.length)
                }
                s[i] == '\'' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != '\'' && s[j] != '\n') j += if (s[j] == '\\') 2 else 1
                    val end = minOf(j + 1, s.length)
                    out.append(s, i, end); i = end
                }
                s.startsWith("//", i) -> { val end = s.indexOf('\n', i).let { if (it < 0) s.length else it }; i = end }
                s.startsWith("/*", i) -> { val end = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }; out.append(' '); i = end }
                else -> { out.append(s[i]); i++ }
            }
        }
        return out.toString()
    }

    private val LITERAL = Regex("""true|false|null|-?[0-9.]+[fFL]?|"[^"]*"|[A-Z]\w*\.[A-Z_]+""")

    private fun namedArgValues(args: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var depth = 0
        var at = 0
        fun take(part: String) {
            Regex("""^\s*(\w+)\s*=(?!=)\s*(.*?)\s*$""", RegexOption.DOT_MATCHES_ALL).find(part)
                ?.let { out += it.groupValues[1] to it.groupValues[2] }
        }
        for ((i, c) in args.withIndex()) when (c) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> depth--
            ',' -> if (depth == 0) { take(args.substring(at, i)); at = i + 1 }
        }
        take(args.substring(at))
        return out
    }

    private fun matching(s: String, open: Int): Int {
        val (o, c) = s[open] to when (s[open]) { '(' -> ')'; '{' -> '}'; else -> ']' }
        var depth = 0
        var i = open
        var inString = false
        while (i < s.length) {
            val ch = s[i]
            if (ch == '"' && s[i - 1] != '\\') inString = !inString
            if (!inString) {
                if (ch == o) depth++
                if (ch == c && --depth == 0) return i
            }
            i++
        }
        error("括号不配对")
    }

    private fun lineOf(s: String, at: Int) = s.substring(0, at).count { it == '\n' } + 1

    /** Lua 源码去掉注释（-- 到行尾、--[[ ]] 块），字符串留着。 */
    fun luaCodeOnly(source: String): String =
        source.replace(Regex("""--\[(=*)\[[\s\S]*?]\1]"""), "").replace(Regex("""--[^\n]*"""), "")
}
