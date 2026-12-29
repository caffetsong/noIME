package com.kingzcheung.xime.feedback

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「问题反馈」录日志时，公开版也会写调试级（V/D/I）日志。日志里不能有用户打的字：
 * FileLogger 的调用不能把候选、编码、上屏文字这类变量直接拼进去，只能记长度、个数（`.length`、`.size`）。
 * LogRedactor 是第二道防线（中文、引号里的会换掉），这里是第一道。新写的日志被拦下时改成记长度；
 * 确实不是文字（比如一个数字参数正好叫 candidates）就加进 [allowed]，写清是什么。
 */
class FeedbackLogGuardTest {
    private val root = File("src/main/java")
    /** FileLogger 和系统 Log 都查：调试日志 adb logcat 能读到（#1037）。 */
    private val call = Regex("""\b(FileLogger|Log)\.(v|d|i|w|e|wtf)\s*[({]""")
    private val interpolation = Regex("""\$\{([^}]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)""")
    private val textLike = Regex(
        """^(text|texts|commitText|committed|preedit|preeditText|composition|candidate|candidates|pendingEnglish|pendingEnglishText|""" +
            """surrounding|surroundingText|textBefore|textAfter|beforeCursor|afterCursor|clipText|clip|sentence|word|words|query|""" +
            """keys|input|inputText|typed|typedText|rawInput|selectedText|phrase|pinyin|spelling)$"""
    )
    private val safeSuffix = Regex("""\.(length|size|isEmpty\(\)|isNotEmpty\(\)|isBlank\(\)|isNotBlank\(\)|count\(\)|hashCode\(\)|javaClass)""")

    /** 文件名:表达式 → 为什么不是文字。 */
    private val allowed = mapOf(
        "SetupGuide.kt:plan.input" to "推荐设置里选的打字方式（枚举），不是打的字",
        "ImeSessionController.kt:candidates" to "T9DigitPreeditLog.note 的候选个数（Int）",
    )

    @Test
    fun logCallsDoNotCarryTypedText() {
        val offenders = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val src = file.readText()
            call.findAll(src).forEach { m ->
                val body = callBody(src, m.range.last)
                interpolation.findAll(body).forEach { im ->
                    val expr = (im.groups[1]?.value ?: im.groups[2]?.value ?: "").trim()
                    val last = expr.substringBefore('.').let { head ->
                        // 取「a.b.c」里最后一个不带括号的名字；带安全后缀的整个放过。
                        expr.split('.', '?', '!', ' ').lastOrNull { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) } ?: head
                    }
                    if (safeSuffix.containsMatchIn(expr)) return@forEach
                    if (!textLike.matches(last)) return@forEach
                    if ("${file.name}:$expr" in allowed) return@forEach
                    val line = src.substring(0, m.range.first).count { it == '\n' } + 1
                    offenders += "${file.relativeTo(root)}:$line: $expr"
                }
            }
        }
        assertTrue("这些日志会把打的字写进去，改成记长度或个数：\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    /** 从开括号起到对应的闭括号为止（简单数括号，字符串里的括号少见，够用）。 */
    private fun callBody(src: String, open: Int): String {
        var depth = 0
        for (i in open until minOf(src.length, open + 2000)) {
            when (src[i]) {
                '(', '{' -> depth++
                ')', '}' -> { depth--; if (depth == 0) return src.substring(open, i + 1) }
            }
        }
        return src.substring(open, minOf(src.length, open + 2000))
    }
}
