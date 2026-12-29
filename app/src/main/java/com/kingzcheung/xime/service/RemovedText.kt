package com.kingzcheung.xime.service

import com.kingzcheung.xime.settings.IncognitoState

/**
 * 刚在光标前删掉（或正选中要换掉）的是哪几个字（2026-12-26）。
 *
 * 打错了退格重打同样的键，以前首选还是刚删掉的那个：前后文都没变，引擎不知道你已经说过不要它。
 *
 * 退格时不问宿主（宿主忙时一次要等很久），这里只记着自己上屏后输入框里的一小段字。开始打下一个词时本来就要读
 * 光标前后的字，和记着的一比，中间少了的就是删掉的。对不上（换了地方、别处改过字）就当不知道。
 *
 * - 只算删过字以后的第一次组词；上屏以后清掉。发送后输入框空了不算删。
 * - 只在内存里，跟着输入连接走（[TrackedInputConnection]），不写文件、不联网；密码框、无痕时不记。
 */
internal class RemovedText {
    /** 光标附近的字，自己上屏后的样子。 */
    private var text = ""
    /** 光标前面到这里；[until] 前面是删掉的，还没换上新的。 */
    private var at = 0
    private var until = 0
    /** 上次上屏以后用退格删了几个字；[replacing]：正选中着一段，打字会换掉它。 */
    private var erased = 0
    private var replacing = false
    /** 上次读过以后又删过字、换过地方：[at] 不算数了。 */
    private var stale = true

    /** 密码框、终端：什么也不记。 */
    private var disabled = false

    /** 新输入框：之前的一律不算。 */
    @Synchronized fun started(enabled: Boolean) { clear(); disabled = !enabled }

    @Synchronized fun erased(count: Int) {
        if (count <= 0 || disabled) return
        erased = (erased + count).coerceAtMost(MAX_TEXT)
        stale = true
    }

    /**
     * 宿主报来光标在 [start]，[range]：选中着一段。自己没删过字，光标却回到了开头：多半是发出去、输入框清空了，
     * 之后再按的退格什么也没删，不能算到发出去的那句头上。
     */
    @Synchronized fun selected(range: Boolean, start: Int) {
        if (!range && start == 0 && erased == 0 && !replacing && at > 0) { clear(); return }
        replacing = range
        stale = true
    }

    /** 光标处上屏了 [inserted]。 */
    @Synchronized fun committed(inserted: CharSequence?) {
        if (inserted.isNullOrEmpty() || disabled) return
        if (IncognitoState.active) { clear(); return }
        // 删过字又没读过（退格以后直接点标点）：不知道光标在记着的哪里。
        if (stale && erased > 0) text = ""
        if (text.isEmpty()) { at = 0; until = 0 }
        text = text.substring(0, at) + inserted + text.substring(until)
        at += inserted.length
        until = at
        erased = 0
        replacing = false
        trim()
    }

    /**
     * 要开始组词，光标前读到 [before]（最多要了 [asked] 个字符）、后面读到 [after]（最多 [EditorTextMemory.AFTER] 个；没读到传 null）。
     * 返回刚删掉的字；没删、不知道时 null。同一处读几次答案一样。
     */
    @Synchronized fun read(before: String, asked: Int, after: String?): String? {
        if (disabled) return null
        if (IncognitoState.active) { clear(); return null }
        // 后面的字没读到（宿主正忙）：这次说不出，记着的留着。
        if (after == null) return null
        if (before.isEmpty() && after.isEmpty() && erased < text.length && !replacing) { clear(); return null }
        val place = find(before, before.length < asked, after)
        if (place == null) {
            text = before + after
            at = before.length
            until = at
            erased = 0
            stale = false
            return null
        }
        at = place.first
        until = place.second
        stale = false
        if (at == until) { erased = 0; return null }
        return text.substring(at, until)
    }

    @Synchronized fun clear() { text = ""; at = 0; until = 0; erased = 0; replacing = false; stale = true }

    /** 记着的字里光标在哪、删到哪：前面接得上 [before]，后面接得上 [after]。先找一个字没少的地方。 */
    private fun find(before: String, whole: Boolean, after: String): Pair<Int, Int>? {
        if (text.isEmpty()) return null
        val open = after.length >= EditorTextMemory.AFTER  // 后面还有没读到的
        fun follows(from: Int): Boolean {
            val rest = text.length - from
            return if (rest <= after.length) text.startsWith(after.take(rest), from) && (rest == after.length || open && rest >= MIN_MATCH)
                else open && text.startsWith(after, from)
        }
        fun ends(end: Int): Boolean {
            val shared = minOf(before.length, end)
            if (!text.regionMatches(end - shared, before, before.length - shared, shared)) return false
            // 输入框开头都读到了：记着的也得正好从开头算起。
            return if (whole && shared == before.length) end == shared else shared >= MIN_MATCH
        }
        val ends = (text.length downTo 0).filter(::ends)
        ends.firstOrNull(::follows)?.let { return it to it }
        // 少的正好是退格删的那么多才算：在两处各删过、别处也改过的，说不清是哪几个字。
        for (length in if (replacing) 1..minOf(text.length, MAX_REMOVED) else erased..minOf(erased, MAX_REMOVED))
            for (end in ends) if (end + length <= text.length && follows(end + length)) return end to end + length
        return null
    }

    private fun trim() {
        val drop = at - MAX_TEXT
        if (drop > 0) { text = text.substring(drop); at -= drop; until -= drop }
        if (text.length - at > MAX_TEXT) text = text.substring(0, at + MAX_TEXT)
    }

    companion object {
        private const val MAX_TEXT = 96
        /** 一次删得比这还多，多半是重写，不是改一个词。 */
        const val MAX_REMOVED = 16
        /** 前后至少有这么多字对得上才算同一处。 */
        private const val MIN_MATCH = 4
    }
}
