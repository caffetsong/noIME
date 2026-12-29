package com.kingzcheung.xime.service

/**
 * 这个输入连接是不是「不留字」的空壳：投屏、远程桌面这类应用收到字就转给对面，自己不存，光标前后永远读出空串
 * （系统的 `BaseInputConnection` 不带编辑器时就是这样）。声明成 TYPE_NULL 的另按终端处理（[TerminalEditor]），
 * 这里认的是声明成普通文本框的。
 *
 * 移光标时读到空串，本来要当作「到头了」、不发方向键（#403：文末再发右键，宿主会把焦点移走、键盘收起），
 * 在空壳里光标就永远移不动（#732）。要有证据才算空壳：在这个连接里上过屏，却从没读回过一个字，
 * 宿主也从没报过大于 0 的光标位置。真输入框、发送后清空的聊天框都会有其中一样，照旧到头就停。
 *
 * 每个连接一份，只记真假，不记文字。
 */
internal class KeepsNoText {
    private var committed = false
    private var seen = false
    private var composing = false

    /** 上过屏，又没有任何迹象说明字留在了框里。 */
    val suspected: Boolean @Synchronized get() = committed && !seen

    @Synchronized fun committed(text: CharSequence?, accepted: Boolean) {
        composing = false
        if (accepted && !text.isNullOrEmpty()) committed = true
    }

    /** 组合区里的编码空壳也读得回来（上屏才转走），这时读到的不算数。 */
    @Synchronized fun composingSet(text: CharSequence?) { composing = !text.isNullOrEmpty() }

    /** 编码原样定格：空壳这时把它转走，和上屏一样。 */
    @Synchronized fun composingFinished() {
        if (composing) committed = true
        composing = false
    }

    /** 真向宿主读到的光标前（后）文字。 */
    @Synchronized fun read(text: CharSequence?) { if (!composing && !text.isNullOrEmpty()) seen = true }

    @Synchronized fun selectionReported(start: Int, end: Int) { if (!composing && maxOf(start, end) > 0) seen = true }
}
