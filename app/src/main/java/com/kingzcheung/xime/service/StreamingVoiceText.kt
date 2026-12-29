package com.kingzcheung.xime.service

import android.os.SystemClock
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** 工具栏语音实时上屏；只修订仍在光标前、内容完全匹配的本句尾部。 */
internal class StreamingVoiceText(
    private val clockMs: () -> Long = { SystemClock.uptimeMillis() },
) {
    private var previousResult = ""
    private var visibleTail = ""
    private var frozenPrefix = ""
    private var ownedCursor: Int? = null
    /** 最近几次自身异步写入后的尾部快照，容忍宿主 getTextBeforeCursor / getExtractedText 滞后 1～2 拍。 */
    private val inFlightTails = ArrayDeque<String>()
    private var lastWriteAtMs = 0L

    /** 最近一次写完后光标该在的位置；没写过、读不到或用户动过光标时为 null。 */
    val writeEnd: Int? get() = ownedCursor

    fun reset() {
        previousResult = ""
        visibleTail = ""
        frozenPrefix = ""
        ownedCursor = null
        inFlightTails.clear()
        lastWriteAtMs = 0L
    }

    /** 写入的框换了：已显示的字留在原来的框，之后只把新识别出的增量写进新框。 */
    fun detach() {
        frozenPrefix = previousResult
        visibleTail = ""
        ownedCursor = null
        inFlightTails.clear()
    }

    fun update(ic: InputConnection, text: String) {
        val now = clockMs()
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        val cursor = extracted?.takeIf { it.startOffset >= 0 && it.selectionEnd >= 0 }
            ?.let { it.startOffset + it.selectionEnd }
        val selection = ic.getSelectedText(0)
        if (!selection.isNullOrEmpty()) {
            // 用户主动选区期间不能用识别结果覆盖选中文字。
            frozenPrefix = text
            ownedCursor = null
            visibleTail = ""
            inFlightTails.clear()
            previousResult = text
            return
        }
        if (visibleTail.isNotEmpty() && userModifiedTail(ic, cursor, now)) {
            // 用户编辑/移动过光标：已显示前缀保持原样，后续只追加新识别的增量。
            frozenPrefix = previousResult
            ownedCursor = null
            visibleTail = ""
            inFlightTails.clear()
        }
        val next = when {
            frozenPrefix.isEmpty() -> text
            text.startsWith(frozenPrefix) -> text.removePrefix(frozenPrefix)
            else -> {
                // 二遍整句定稿或流式回改可能修订了冻结前缀内部的错字：通过前缀最小编辑对齐定位冻结边界，
                // 保持用户已编辑过的前文不动，同时继续把冻结边界之后的新增/二遍修订文字正常上屏，绝不静默整段丢弃。
                val cut = projectFrozenBoundary(frozenPrefix, text)
                frozenPrefix = text.substring(0, cut)
                text.substring(cut)
            }
        }
        if (next != visibleTail) {
            val keep = commonPrefixLength(visibleTail, next)
            val deleteLen = visibleTail.length - keep
            val addText = next.substring(keep)
            if (deleteLen > 0 || addText.isNotEmpty()) {
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    if (deleteLen > 0) ic.deleteSurroundingText(deleteLen, 0)
                    if (addText.isNotEmpty()) ic.commitText(addText, 1)
                } finally { ic.endBatchEdit() }
            }
            if (inFlightTails.size >= 4) inFlightTails.removeFirst()
            if (visibleTail.isNotEmpty()) inFlightTails.addLast(visibleTail)
            lastWriteAtMs = now
            val baseCursor = ownedCursor ?: cursor
            ownedCursor = baseCursor?.let { it + next.length - visibleTail.length }
            visibleTail = next
        } else if (cursor != null) {
            ownedCursor = cursor
        }
        previousResult = text
    }

    private fun userModifiedTail(ic: InputConnection, cursor: Int?, nowMs: Long): Boolean {
        val askLen = minOf(visibleTail.length, MAX_VERIFY_CHARS)
        val before = ic.getTextBeforeCursor(askLen, 0)?.toString()
        if (before != null) {
            // 完整匹配，或宿主对 getTextBeforeCursor 做了长度截断但返回的尾部完全吻合：文字仍在光标前未被用户改动。
            if (before == visibleTail.takeLast(askLen) ||
                (before.length >= MIN_CAPPED_MATCH_CHARS && visibleTail.endsWith(before))
            ) {
                return false
            }
            // 30 ms 逐字吐字期间，WebView / 异步输入框可能尚未反映上一拍刚发出的 commitText。
            if (nowMs - lastWriteAtMs <= IN_FLIGHT_GRACE_MS &&
                inFlightTails.any { tail -> tail.isNotEmpty() && before == tail.takeLast(minOf(tail.length, askLen)) }
            ) {
                return false
            }
            return true
        }
        return ownedCursor != null && cursor != null && cursor != ownedCursor
    }

    companion object {
        private const val MAX_VERIFY_CHARS = 96
        private const val MIN_CAPPED_MATCH_CHARS = 32
        private const val IN_FLIGHT_GRACE_MS = 280L
        private const val TRAILING_FROZEN_MARKS = "，。？！、；：,.?!;:"

        internal fun commonPrefixLength(a: String, b: String): Int {
            val limit = minOf(a.length, b.length)
            var i = 0
            while (i < limit && a[i] == b[i]) i++
            if (i in 1 until limit && Character.isLowSurrogate(a[i])) i--
            else if (i in 1 until a.length && i == b.length && Character.isHighSurrogate(a[i - 1])) i--
            return i
        }

        /**
         * 在修订后的整串 [revised] 中找到与旧 [frozen] 对应的前缀结束下标（只吃掉属于旧冻结段的文字及紧随其后的句末标点）。
         */
        internal fun projectFrozenBoundary(frozen: String, revised: String): Int {
            if (frozen.isEmpty() || revised.isEmpty()) return 0
            if (revised.startsWith(frozen)) return frozen.length
            val n = frozen.length
            val m = minOf(revised.length, n + maxOf(16, n / 2))
            var prev = IntArray(m + 1) { 0 }
            // 标准半全局编辑距离：frozen 全部匹配完时在 revised[0..j] 找代价最小的前缀终点 j。
            prev = IntArray(m + 1) { it }
            var cur = IntArray(m + 1)
            for (i in 1..n) {
                cur[0] = i
                val fc = frozen[i - 1]
                for (j in 1..m) {
                    val cost = if (fc == revised[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                }
                val tmp = prev; prev = cur; cur = tmp
            }
            var bestJ = 0
            var bestScore = Int.MAX_VALUE
            for (j in 0..m) {
                // 距离相同时取更靠近 frozen 长度的位置，避免把后续新增的重复字吞入冻结区。
                val tieBreak = kotlin.math.abs(j - n)
                val score = prev[j] * 1024 + tieBreak
                if (score < bestScore) {
                    bestScore = score
                    bestJ = j
                }
            }
            var cut = bestJ
            if (cut in 1 until revised.length && Character.isLowSurrogate(revised[cut])) cut++
            // 旧句本身没有标点、二遍给旧句末尾补上的句读标点归入旧句（不往用户已手改的文字后面再冒一个孤立标点）。
            while (cut < revised.length && revised[cut] in TRAILING_FROZEN_MARKS) cut++
            return cut
        }
    }
}
