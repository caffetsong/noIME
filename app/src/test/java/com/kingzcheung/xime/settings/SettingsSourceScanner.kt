package com.kingzcheung.xime.settings

import java.io.File

/**
 * 读 app/src/main/java 的源码，找出每个 SharedPreferences 键在哪写、在哪读、读它的函数被谁调用（12-13 他：
 * 「排查所有设置项和实际功能不符的都改了」）。只看源码文字，不编译、不跑界面，新加的设置、新写的页面不用登记就会被扫到。
 *
 * - 键：put*／remove 的第一个参数，写成字面量或字符串常量（const val X = "…"）的都认；拼出来的键（"x_$id"）认不出，不管。
 * - 读：get*／contains 的第一个参数；偏好监听里（`when (key)`、OnSharedPreferenceChangeListener）提到的键常量也算读。
 * - 调用：`Owner.fn(`（Owner 是 fn 所在的 object/class），同一个文件里的 `fn(`，以及全项目只有一个叫 fn 的函数时的
 *   `x.fn(`、`fn(`、`::fn`。重名的函数（read、load……）只认前两种，免得随便一个同名调用就算接上了。
 */
internal class SettingsSourceScanner(root: File) {
    data class Fn(val file: String, val name: String, val owner: String?, val start: Int, val end: Int)
    data class Site(val file: String, val fn: Fn?, val line: Int) {
        override fun toString() = "$file:$line" + (fn?.let { " ${it.name}()" } ?: "")
    }

    /** 路径相对 com/kingzcheung/xime/。 */
    val sources: Map<String, String> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .associate { it.relativeTo(root).invariantSeparatorsPath.removePrefix("com/kingzcheung/xime/") to it.readText() }

    val constants: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        val rx = Regex("""\b(?:const\s+)?val\s+(\w+)\s*(?::\s*String\s*)?=\s*"([^"$\\]+)"""")
        for (text in sources.values) for (m in rx.findAll(text)) getOrPut(m.groupValues[1]) { mutableSetOf() } += m.groupValues[2]
    }

    private val functions: Map<String, List<Fn>> = sources.mapValues { (file, text) ->
        val decls = Regex("""(?m)^([ \t]*)(?:[\w@]+\s+)*(?:object|class|interface)\s+(\w+)""").findAll(text)
            .map { Triple(it.range.first, it.groupValues[1].length, it.groupValues[2]) }.toList()
        FUN.findAll(text).map { m ->
            val indent = m.groupValues[1].length
            val owner = decls.lastOrNull { it.first < m.range.first && it.second < indent }?.third
            Fn(file, m.groupValues[2], owner, m.range.first, bodyEnd(text, m.range.last + 1, indent))
        }.toList()
    }
    private val definitions: Map<String, Int> = functions.values.flatten().groupingBy { it.name }.eachCount()

    /** 包住 [pos] 的最里层函数（函数里的局部函数算它自己）。 */
    private fun enclosing(file: String, pos: Int): Fn? =
        functions.getValue(file).filter { pos >= it.start && pos < it.end }.minByOrNull { it.end - it.start }
    private fun lineOf(file: String, pos: Int) = sources.getValue(file).substring(0, pos).count { it == '\n' } + 1

    private fun keysOf(token: String): Set<String> =
        if (token.startsWith("\"")) setOf(token.trim('"')) else constants[token].orEmpty()

    private fun sites(rx: Regex): Map<String, List<Site>> = buildMap<String, MutableList<Site>> {
        for ((file, text) in sources) for (m in rx.findAll(text)) for (key in keysOf(m.groupValues[1]))
            getOrPut(key) { mutableListOf() } += Site(file, enclosing(file, m.range.first), lineOf(file, m.range.first))
    }

    val writes: Map<String, List<Site>> = sites(Regex("""\b(?:put(?:Boolean|String|Int|Float|Long|StringSet)|remove)$KEY_ARG"""))

    val reads: Map<String, List<Site>> = run {
        val direct = sites(Regex("""\b(?:get(?:Boolean|String|Int|Float|Long|StringSet)|contains)$KEY_ARG"""))
            .mapValues { it.value.toMutableList() }.toMutableMap()
        val listener = Regex("""when\s*\(\s*key\s*\)|OnSharedPreferenceChangeListener""")
        val ref = Regex("""(?<![\w"])(?:\w+\.)*([A-Z][A-Z0-9_]+)\b""")
        for ((file, list) in functions) for (fn in list) {
            val body = sources.getValue(file).substring(fn.start, fn.end)
            if (!listener.containsMatchIn(body)) continue
            for (m in ref.findAll(body)) for (key in constants[m.groupValues[1]].orEmpty())
                direct.getOrPut(key) { mutableListOf() } += Site(file, fn, lineOf(file, fn.start + m.range.first))
        }
        direct
    }

    private data class Call(val file: String, val pos: Int, val qualifier: String?, val name: String)
    private val calls: Map<String, List<Call>> = buildList {
        val rx = Regex("""(?:(\w+)\s*\.\s*)?\b(\w+)\s*\(|::(\w+)\b""")
        val definition = Regex("""fun\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?$""")
        for ((file, text) in sources) for (m in rx.findAll(text)) {
            val name = m.groupValues[2].ifEmpty { m.groupValues[3] }
            if (m.groupValues[2].isNotEmpty() && definition.containsMatchIn(text.substring(maxOf(0, m.range.first - 60), m.range.first))) continue
            add(Call(file, m.range.first, m.groupValues[1].ifEmpty { null }, name))
        }
    }.groupBy { it.name }

    fun callers(fn: Fn): List<Site> = calls[fn.name].orEmpty().filter { c ->
        c.qualifier == fn.owner && fn.owner != null || c.qualifier == null && c.file == fn.file || definitions[fn.name] == 1
    }.map { Site(it.file, enclosing(it.file, it.pos), lineOf(it.file, it.pos)) }

    /** 从 [start] 往调用方找（最多 [depth] 层），第一个满足 [hit] 的位置。 */
    fun reach(start: Site, depth: Int = 6, through: (String) -> Boolean, hit: (String) -> Boolean): Site? {
        val seen = mutableSetOf<Pair<String, String?>>()
        var layer = listOf(start)
        repeat(depth + 1) {
            val next = mutableListOf<Site>()
            for (site in layer) {
                if (!seen.add(site.file to site.fn?.let { "${it.name}@${it.start}" })) continue
                if (hit(site.file)) return site
                val fn = site.fn ?: continue
                if (!through(site.file)) continue
                next += callers(fn)
            }
            layer = next
        }
        return null
    }

    companion object {
        private val FUN = Regex("""(?m)^([ \t]*)(?:(?:private|internal|public|override|inline|suspend|protected|operator|tailrec|@\w+(?:\([^)\n]*\))?)\s+)*fun\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?(\w+)\s*\(""")

        /**
         * 函数在哪结束：[from] 是参数表的 ( 后面。块体按花括号配对；表达式体（= …）到下一行缩进不比 fun 深的代码为止。
         * 只看括号，不细分字符串（字符串里的 { } 一般成对），够分清哪段代码属于哪个函数。
         */
        private fun bodyEnd(text: String, from: Int, indent: Int): Int {
            var i = from
            var depth = 1
            while (i < text.length && depth > 0) { when (text[i]) { '(' -> depth++; ')' -> depth-- }; i++ }
            var angle = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '<' -> angle++
                    c == '>' -> angle--
                    c == '{' && angle <= 0 -> {
                        var d = 0
                        while (i < text.length) {
                            when (text[i]) { '{' -> d++; '}' -> { d--; if (d == 0) return i + 1 } }
                            i++
                        }
                        return text.length
                    }
                    c == '=' && angle <= 0 -> {
                        val lines = Regex("""\n([ \t]*)(\S)""").findAll(text, i)
                        val stop = lines.firstOrNull { it.groupValues[1].length <= indent && it.groupValues[2] !in setOf(".", "?", ")", "+", "-", "|", "&", "]") }
                        return stop?.range?.first ?: text.length
                    }
                    c == '\n' && angle <= 0 && text.substring(i + 1).let { rest ->
                        val next = rest.takeWhile { it == ' ' || it == '\t' }.length
                        next <= indent && rest.getOrNull(next)?.let { it != ':' && it != '{' && it != '=' } == true
                    } -> return i  // 没有函数体（接口、抽象函数）
                }
                i++
            }
            return text.length
        }
        private const val KEY_ARG = """\(\s*(?:[\w.]+\.)?(\w+|"[^"$]+")\s*[,)]"""
    }
}
