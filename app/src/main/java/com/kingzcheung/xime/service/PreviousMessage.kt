package com.kingzcheung.xime.service

import android.os.SystemClock
import com.kingzcheung.xime.settings.IncognitoState

/**
 * 发出上一条消息以后接着打：输入框空了，整句模型就没有前文。这里记着这个键盘刚在同一个应用里上屏的字，
 * 输入框是空的时候当作前文交给引擎（2026-12-23）。
 *
 * KdConv、CrossWOZ 多轮对话 9745 句（只用来量），每句是一轮话的开头，拿自己上一条当前文（32 字），
 * 34 MB 整句重排首选对：九键 63.3% → 66.1%，14 键 67.0% → 68.9%，26 键 74.0% → 76.0%（云端主机引擎，未真机）。
 * 2026-12-24 起记 64 字（自己前几条连着）：没参与调参的 9749 句，首选对九键 6724 → 6824、14 键 7111 → 7182、
 * 26 键 7704 → 7769（Sentence Eval 51496429471）；记 88 字不比 64 好。
 *
 * - 只在内存里，不写文件、不进备份、不联网；进程没了就没了。
 * - 只认同一个输入连接（[owner]，宿主给的那个 InputConnection）：换了聊天对象、换了页面，宿主多半给一个新的连接，
 *   就不再用。前文是别的对话里的时，首选反而变差得更多：同一套 9745 句换成别的对话的上一条，34 MB 九键
 *   63.3% → 60.2%、26 键 74.0% → 71.7%（17 MB 九键 61.1% → 57.4%），所以宁可少用。
 * - 只记 [MAX_CHARS] 个字；换了应用、隔了 [MAX_AGE_MS] 没打字、无痕、密码框和不许学习的输入框都清掉，不记；
 *   粘贴、删字、剪切也清掉（输入框是删空的，或者里面不是自己打的）。
 * - 只在光标前一个字也没有（输入框空着）时才用；输入框里有字时照旧用输入框里的。
 * - 交给引擎时末尾带 [END]：引擎的学习、词组模型把它当成一句话的开头（和输入框空着一样），只有整句重排读它前面的字
 *   （librime-t9 `t9_sentence_scorer.cc`）。学到的东西不会跨两条消息。
 */
internal object PreviousMessage {
    const val MAX_CHARS = 64
    const val MAX_AGE_MS = 5 * 60_000L
    /** 上一条消息到这里为止（引擎 kPreviousMessageEnd）。 */
    const val END = '\u001d'

    private var app: String? = null
    private var owner: Any? = null
    private val text = StringBuilder()
    private var at = 0L

    /** 这个键盘往 [packageName] 的输入框里上屏了 [committed]。 */
    @Synchronized fun committed(packageName: String?, committed: CharSequence?, secret: Boolean,
                                now: Long = SystemClock.elapsedRealtime(), connection: Any? = null) {
        if (committed.isNullOrEmpty()) return
        if (secret || IncognitoState.active || packageName.isNullOrEmpty()) { clear(); return }
        if (packageName != app || connection !== owner || now - at > MAX_AGE_MS) {
            text.setLength(0); app = packageName; owner = connection
        }
        text.append(committed)
        if (text.length > MAX_CHARS) text.delete(0, text.length - MAX_CHARS)
        at = now
    }

    /** 输入框空着时的前文：同一个应用里不久前上屏的字；没有时 null。 */
    @Synchronized fun context(packageName: String?, secret: Boolean, now: Long = SystemClock.elapsedRealtime(),
                              connection: Any? = null): String? {
        if (secret || IncognitoState.active || packageName.isNullOrEmpty() || packageName != app || connection !== owner) return null
        if (now - at > MAX_AGE_MS) { clear(); return null }
        return text.toString().takeIf { it.isNotBlank() }
    }

    @Synchronized fun clear() { text.setLength(0); app = null; owner = null; at = 0L }

    /**
     * 整句的前文：光标前 [length] 个字；输入框空着（读到空串）时换成 [PreviousMessage] 里的。读不到（null）照旧 null。
     */
    fun before(read: CharSequence?, packageName: String?, secret: Boolean, now: Long = SystemClock.elapsedRealtime(),
               connection: Any? = null): String? {
        val text = read?.toString() ?: return null
        return if (text.isEmpty()) context(packageName, secret, now, connection)?.let { it + END } ?: text else text
    }
}
