package com.kingzcheung.xime.service

/**
 * 空格要上屏的候选：哪一版的第几个，见 ImeSessionController.refineForSpace。
 * [text] 不空时直接上屏这几个字：看清的那个整句已经不在新的候选里，引擎没有它可选。九键先选好的前半句已经接在前面。
 */
internal data class SpacePick(val state: CandidateState, val index: Int, val text: String? = null)

/** 第 [index] 个候选的字，只在它把拼音全用上时给（音节数和字数一样）；只用掉一部分的不能直接上屏文字。 */
internal fun CandidateState.wholeSentenceAt(index: Int): String? = candidates.getOrNull(index)?.takeIf { text ->
    text.isNotEmpty() && text.codePointCount(0, text.length) == preeditText.split(' ', '\'').count { it.isNotEmpty() }
}

/** 一次空格：什么时候按下的（uptime 毫秒），按下时已经看清的是哪个候选（来不及看是 null）。 */
internal class SpacePress(val at: Long, val seen: SpacePick? = null)

/**
 * 同一串编码整理过以后，原来第 [index] 个候选在 [latest] 这一页的位置：字和读音都一样的优先，再认字一样的。
 * 不比拼音回显：九键整理后首选换了读音，回显跟着变，编码还是那一串。
 */
internal fun CandidateState.rowIn(latest: CandidateState, index: Int): Int? {
    val text = candidates.getOrNull(index) ?: return null
    val comment = candidateComments.getOrNull(index)
    val same = latest.candidates.indices.filter { latest.candidates[it] == text }
    return same.firstOrNull { latest.candidateComments.getOrNull(it) == comment } ?: same.firstOrNull()
}

/**
 * 一版候选是什么时候放上候选栏的，用来判断按空格的人有没有可能看过它。
 *
 * 看见一行新出来的字、认清、再决定按哪里，最快也要四分之一秒左右；比 [SEEN_MS] 更早按下的空格，是打完就按，
 * 不是照着候选按的。这时上屏整理后的首选，不会和「看见什么就上屏什么」冲突。
 */
internal class ShownFrame {
    private var revision = -1L
    private var at = 0L
    private var state: CandidateState? = null
    /** 同一串编码里，上一版已经看清、刚被整理换掉的候选，和换掉的时刻。 */
    private var replaced: CandidateState? = null
    private var replacedAt = 0L
    private var replacedShownAt = 0L

    @Synchronized fun onShown(revision: Long, now: Long, state: CandidateState? = null) {
        if (revision == this.revision) return
        val before = this.state
        if (before == null || state == null || !before.sameKeysAs(state)) replaced = null
        else if (now - at >= SEEN_MS) {
            replaced = before
            replacedShownAt = at
            replacedAt = now
        }
        this.revision = revision
        this.state = state
        at = now
    }

    /**
     * 看清了旧的一版、新的一版刚换上还来不及看就按下时，看见的是旧的那一版；不是这种情况返回 null。
     * 旧的一版也按「按下那一刻」算有没有看清：打完马上按、整理慢了一点才换上的，按的时候谁也没看清。
     */
    @Synchronized fun seenBeforeReplaced(pressedAt: Long): CandidateState? =
        replaced?.takeIf { pressedAt - replacedAt < SEEN_MS && pressedAt - replacedShownAt >= SEEN_MS }

    /** 不知道的那一版当作还没画出来：没画出来就没人看过。 */
    @Synchronized fun wasSeen(revision: Long, pressedAt: Long): Boolean =
        revision == this.revision && pressedAt - at >= SEEN_MS

    companion object { const val SEEN_MS = 250L }
}
