package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.IncognitoState

/**
 * 光标前这一段里，哪些是在这个键盘上打出来的：只留结尾 [MAX_CHARS] 个字，只在内存里，每个输入连接一份。
 *
 * 英文记忆（[com.kingzcheung.xime.settings.EnglishWordMemory]）按空格、标点、回车读光标前的词。输入框里的字也可能是粘贴的
 * （邀请码、复制的密码）或别人写的，那些不能记下来以后当候选显示；记之前拿这里核对，词要整个在这里打过才算。
 * 退格只去掉删了的字，打错改对的词照样记得住；移光标、粘贴、无痕以后从头算。
 */
internal class TypedTail {
    private val typed = StringBuilder()
    private var composing: CharSequence? = null

    val text: String @Synchronized get() = typed.toString()

    @Synchronized fun committed(text: CharSequence?) {
        composing = null
        append(text)
    }

    @Synchronized fun composingSet(text: CharSequence?) { composing = text }

    /** 光标前的一段重新变成组字状态，后面的上屏会换掉它：已经打过的字不动。 */
    @Synchronized fun composingRegion() { composing = null }

    @Synchronized fun composingFinished() { append(composing); composing = null }

    @Synchronized fun deleted(count: Int) { typed.setLength((typed.length - count.coerceAtLeast(0)).coerceAtLeast(0)) }

    @Synchronized fun clear() { typed.setLength(0); composing = null }

    private fun append(text: CharSequence?) {
        if (text.isNullOrEmpty()) return
        if (IncognitoState.active) { typed.setLength(0); return }
        typed.append(text)
        if (typed.length > MAX_CHARS) typed.delete(0, typed.length - MAX_CHARS)
    }

    companion object { const val MAX_CHARS = 64 }
}
