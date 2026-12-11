package com.kingzcheung.xime.feedback

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 录下的一段日志（「问题反馈」页的一行）。正文在 files/feedback/recordings/<id>/log.txt，
 * 录完那一刻的机型和设置在同一目录 device.json（设置之后改了，也还是出问题时的样子）。
 */
data class Recording(
    val id: String,
    val mode: Mode,
    /** 开始、结束时间（毫秒，手机时间）。 */
    val startedAt: Long,
    val endedAt: Long,
    val lines: Int,
    val bytes: Long,
    val uploaded: Boolean = false,
    /** 闪退、卡死时自动存的那段：系统给的原因（如「闪退 NullPointerException」），其余为空。 */
    val crash: String = "",
) {
    enum class Mode(val id: String, val label: String) {
        MANUAL("manual", "手动录"),
        ALWAYS("always", "持续记录"),
        CRASH("crash", "出错时自动存");

        companion object {
            fun of(id: String?): Mode? = entries.firstOrNull { it.id == id }
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("mode", mode.id).put("start", startedAt).put("end", endedAt)
        .put("lines", lines).put("bytes", bytes).put("uploaded", uploaded).put("crash", crash)

    companion object {
        fun fromJson(o: JSONObject): Recording? {
            val id = o.optString("id").takeIf { ID.matches(it) } ?: return null
            val mode = Mode.of(o.optString("mode")) ?: return null
            return Recording(id, mode, o.optLong("start"), o.optLong("end"), o.optInt("lines"), o.optLong("bytes"),
                o.optBoolean("uploaded"), o.optString("crash"))
        }

        val ID = Regex("""[0-9a-z]{6,24}""")
    }
}

/** 填好的一份反馈：用户写的问题、自动附上的机型和设置、勾选的几段日志。 */
data class FeedbackReport(
    /** 反馈编号，6 位，不含容易看错的 0 O 1 I L。用户到群里说这个编号，作者就能找到这份。 */
    val code: String,
    val problem: String,
    val steps: String,
    val device: List<Pair<String, String>>,
    val settings: List<Pair<String, String>>,
    val logs: List<Part>,
) {
    data class Part(val id: String, val mode: Recording.Mode, val startedAt: Long, val endedAt: Long, val crash: String, val text: String)

    /** 上传用：一份 JSON（接收端 feedback_report.py 照这个检查）。 */
    fun toUploadJson(writer: String, appVersion: String, sentAt: Long): String {
        val o = JSONObject()
            .put("format", FORMAT).put("v", VERSION).put("writer", writer).put("app", appVersion)
            .put("id", code).put("sent", isoUtc(sentAt))
            .put("problem", problem.take(MAX_PROBLEM)).put("steps", steps.take(MAX_STEPS))
            .put("device", JSONObject().apply { device.forEach { (k, v) -> put(k, v) } })
            .put("settings", JSONObject().apply { settings.forEach { (k, v) -> put(k, v) } })
        val parts = JSONArray()
        trimLogs(logs, MAX_LOG_CHARS).forEach { p ->
            parts.put(JSONObject().put("id", p.id).put("mode", p.mode.id).put("start", isoUtc(p.startedAt))
                .put("end", isoUtc(p.endedAt)).put("crash", p.crash).put("text", p.text))
        }
        o.put("logs", parts)
        return o.toString()
    }

    /** 分享用：一份看得懂的文字（发到 QQ、微信也能直接打开看）。 */
    fun toShareText(appVersion: String, sentAt: Long): String = buildString {
        append("NoIME 问题反馈 ").append(code).append('\n')
        append("版本 ").append(appVersion).append(" · 发出时间 ").append(local(sentAt)).append("\n\n")
        append("【出了什么问题】\n").append(problem.take(MAX_PROBLEM)).append("\n\n")
        if (steps.isNotBlank()) append("【怎么弄出来的】\n").append(steps.take(MAX_STEPS)).append("\n\n")
        append("【机型和系统】\n")
        device.forEach { (k, v) -> append(k).append("：").append(v).append('\n') }
        append("\n【键盘设置】（").append(settings.size).append(" 项）\n")
        settings.forEach { (k, v) -> append(k).append(" = ").append(v).append('\n') }
        trimLogs(logs, MAX_LOG_CHARS).forEachIndexed { i, p ->
            append("\n【日志 ").append(i + 1).append("】").append(p.mode.label).append(' ')
                .append(local(p.startedAt)).append(" ～ ").append(local(p.endedAt))
            if (p.crash.isNotEmpty()) append(" · ").append(p.crash)
            append('\n').append(p.text)
            if (!p.text.endsWith('\n')) append('\n')
        }
    }

    companion object {
        const val FORMAT = "cyime-feedback"
        const val VERSION = 1
        const val MAX_PROBLEM = 1000
        const val MAX_STEPS = 2000
        const val MIN_PROBLEM = 4
        /** 几段日志合起来最多这么多字；超了每段都去掉最前面的，留最后出问题那一截。 */
        const val MAX_LOG_CHARS = 3_000_000
        const val MAX_PARTS = 10

        private const val CODE_CHARS = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
        private val random = SecureRandom()

        fun newCode(): String = buildString { repeat(6) { append(CODE_CHARS[random.nextInt(CODE_CHARS.length)]) } }

        fun validCode(code: String): Boolean = code.length == 6 && code.all { it in CODE_CHARS }

        /** 超出 [budget] 时按比例从每段的开头去掉整行，并在开头说明去掉了几行。 */
        fun trimLogs(parts: List<Part>, budget: Int): List<Part> {
            val kept = parts.take(MAX_PARTS)
            val total = kept.sumOf { it.text.length }
            if (total <= budget) return kept
            return kept.map { p ->
                val allow = (p.text.length.toLong() * budget / total).toInt()
                if (p.text.length <= allow) return@map p
                var cut = p.text.length - allow
                cut = p.text.indexOf('\n', cut).let { if (it < 0) p.text.length else it + 1 }
                val dropped = p.text.substring(0, cut).count { it == '\n' }
                p.copy(text = "（前面 $dropped 行太长，没带上）\n" + p.text.substring(cut))
            }
        }

        private fun isoUtc(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        private fun local(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(ms))
    }
}

/**
 * 「相关设置」：只带开关、数字和像「pinyin_14」这样的选项名，不带用户自己写的内容。
 * 名字里像文字内容、账号、地址、密钥的整项不带；值里有非 ASCII、空白以外的怪字符、太长的不带。
 */
object SettingsSnapshot {
    private val SKIP_KEY = Regex(
        """(?i)((^|_)texts?$|phrase|correction|custom_words|word_list|token|secret|password|passwd|api_?key|cookie|url|host|address|""" +
            """email|account|user_?name|nickname|path|uri|clip|history|recent|contact|device_id|serial|ip\b)"""
    )
    private val SAFE_VALUE = Regex("""[A-Za-z0-9_.,:;/+\-|#\[\]{}= ]{0,400}""")
    private val IP = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")

    fun filter(prefix: String, all: Map<String, *>): List<Pair<String, String>> = all.entries
        .asSequence()
        .filter { (k, _) -> !SKIP_KEY.containsMatchIn(k) }
        .mapNotNull { (k, v) ->
            val value = when (v) {
                is Boolean, is Int, is Long, is Float, is Double -> v.toString()
                is String -> v.takeIf { SAFE_VALUE.matches(it) && !IP.containsMatchIn(it) && LogRedactor.contact(it) == it }
                is Set<*> -> v.filterIsInstance<String>().sorted().joinToString(",")
                    .takeIf { it.length <= 400 && SAFE_VALUE.matches(it) }
                else -> null
            } ?: return@mapNotNull null
            "$prefix$k" to value
        }
        .sortedBy { it.first }
        .toList()
}

/**
 * 把几个进程各自录的文件按时间排成一份。每行开头是「yyyy-MM-dd HH:mm:ss.SSS」；
 * 不以时间开头的行（异常的堆栈）跟着上一行走。主进程不加标记，其他进程在时间后加「[asr]」这样的名字。
 */
object LogMerge {
    private const val STAMP = 23
    private val STAMPED = Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} .*""")

    fun merge(files: List<Pair<String, List<String>>>): List<String> {
        data class Block(val stamp: String, val order: Int, val lines: List<String>)
        val blocks = ArrayList<Block>()
        var order = 0
        for ((label, lines) in files) {
            var current: MutableList<String>? = null
            var stamp = ""
            fun close() { current?.let { blocks += Block(stamp, order++, it) }; current = null }
            for (line in lines) {
                if (STAMPED.matches(line)) {
                    close()
                    stamp = line.substring(0, STAMP)
                    current = mutableListOf(if (label.isEmpty()) line else line.substring(0, STAMP) + " [$label]" + line.substring(STAMP))
                } else if (current != null) {
                    current!!.add(line)
                } else if (line.isNotEmpty()) {
                    current = mutableListOf(line)
                }
            }
            close()
        }
        return blocks.sortedWith(compareBy<Block> { it.stamp }.thenBy { it.order }).flatMap { it.lines }
    }
}
