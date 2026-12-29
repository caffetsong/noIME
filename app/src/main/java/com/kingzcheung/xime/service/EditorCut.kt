package com.kingzcheung.xime.service

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import com.kingzcheung.xime.keyboard.CtrlShortcuts

/**
 * 剪切（编辑面板「剪切」、按住 !@# 的 Ctrl+X、九键 Ctrl+5、手势剪切）：剪下来的字要真的从输入框里拿走。
 *
 * 1. 先让输入框自己剪切（performContextMenuAction）。接的输入框和以前完全一样。
 * 2. 输入框不接剪切菜单（返回 false）：发一次真的 Ctrl+X，交给输入框自己的快捷键。这是 11-03 以前
 *    按住 !@# 拖到 X 的做法（11-03 为修微信收到模拟 Ctrl+A 不全选，A/C/X/V 改走编辑面板）。
 * 3. 等 [CHECK_MS] 再读一次：选中的字还原样选着（输入框也不认 Ctrl+X），键盘把选中的字写进剪贴板，
 *    再发一次删除键删掉选区。写不进剪贴板就不删，免得字丢了。
 *
 * 12-21 他报「Ctrl+X 在很多输入框都只复制、原内容被保留」：12-01 的兜底在第 2 步直接由键盘复制，
 * 再上屏空串来删，可不少输入框收到空串不删选区，结果只复制了。现在不再上屏空串，删除走删除键，
 * 而且只在输入框自己的剪切和 Ctrl+X 都没剪掉时才由键盘来做。
 *
 * 不补的情况：没选字；密码框（不让复制是应用有意的）；读不出选中的字（无法核对，交给应用）；
 * 等待期间换了输入框、选区变了或开始打拼音。只在主线程调用。日志只记走了哪一步，不记文字。
 */
internal class EditorCut(
    /** 把字写进系统剪贴板，写进去了返回 true。 */
    private val writeClipboard: (CharSequence) -> Boolean,
    private val schedule: (Long, Runnable) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val sendCtrlX: (InputConnection) -> Unit = { connection ->
        CtrlShortcuts.keyEvents('x', SystemClock.uptimeMillis()).forEach { connection.sendKeyEvent(it) }
    },
    private val sendDelete: (InputConnection) -> Unit = { connection -> deleteKeyEvents().forEach { connection.sendKeyEvent(it) } },
    private val log: (String) -> Unit = {},
) {
    private inner class Check(
        val connection: InputConnection,
        val selected: CharSequence,
        val stillCurrent: () -> Boolean,
    ) : Runnable {
        override fun run() {
            if (pending !== this) return
            pending = null
            if (!stillCurrent()) return
            val now = runCatching { connection.getSelectedText(0) }.getOrNull()
            // 选区没了或变了：输入框自己剪掉了（或用户已经接着改了），什么都不做。
            if (now == null || now.toString() != selected.toString()) return
            if (!runCatching { writeClipboard(selected) }.getOrDefault(false)) {
                log("menu=false keys=ctrl+x unchanged, clipboard write failed, kept the text")
                return
            }
            runCatching { sendDelete(connection) }
            log("menu=false keys=ctrl+x unchanged after ${CHECK_MS}ms, copied ${selected.length} chars and sent delete")
        }
    }

    private var pending: Check? = null

    fun cut(connection: InputConnection, password: Boolean, stillCurrent: () -> Boolean) {
        flush()
        if (!password && connection.hasEmptySelection()) return
        if (runCatching { connection.performContextMenuAction(android.R.id.cut) }.getOrDefault(false)) return
        // 密码框不让剪切是应用有意的，键盘不替它复制。
        if (password) return
        // 有的输入框（Compose）不接菜单、自己发剪切键：那时选区已经空了，这里读到空就不再多做。
        val selected = runCatching { connection.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return
        runCatching { sendCtrlX(connection) }
        val check = Check(connection, selected, stillCurrent)
        pending = check
        schedule(CHECK_MS, check)
    }

    /** 上一次剪切还在等核对时又点了剪切：先把上一次核对完，再剪这一次。 */
    private fun flush() {
        val waiting = pending ?: return
        unschedule(waiting)
        waiting.run()
    }

    companion object {
        /** 和 [EditorPaste.CHECK_MS] 一样：输入框处理 Ctrl+X 一般几十毫秒，WebView 要绕一趟网页进程。 */
        const val CHECK_MS = EditorPaste.CHECK_MS

        private fun deleteKeyEvents(): List<KeyEvent> {
            val now = SystemClock.uptimeMillis()
            val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            fun event(action: Int) = KeyEvent(now, now, action, KeyEvent.KEYCODE_DEL, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags)
            return listOf(event(KeyEvent.ACTION_DOWN), event(KeyEvent.ACTION_UP))
        }
    }
}
