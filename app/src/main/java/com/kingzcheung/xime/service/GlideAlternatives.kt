package com.kingzcheung.xime.service

import com.kingzcheung.xime.rime.RimeCandidate
import com.kingzcheung.xime.rime.RimeProcessResult

/**
 * 中文滑行的备选（#294：只出一个结果；抬手落在两键之间，小鹤 dj 但 出成 dh 当）。
 *
 * 一笔识别出的前几个编码里，首选照常交给 Rime；其后 [MAX] 个各在独立会话里预览一次，
 * 取各自的第一个候选，插在候选栏首选之后。点一次即换码并选中所见文字，
 * 只选中一部分时仍由引擎保留后续编码。编码一变（接着打字、删字、上屏）就不再给。
 */
internal class GlideAlternatives {
    /** [input] 是换成这个编码后的整个输入，[caret] 是换完后的光标。 */
    data class Choice(val text: String, val input: String, val caret: Int)

    /**
     * [input] 是这一笔打完后的整个输入；在它出现之前（这一笔的编码还在一个个键地打）不作废，
     * 出现过以后输入一变就作废。
     */
    data class Entry(
        val input: String,
        val caret: Int,
        val schema: String,
        val session: Long,
        val choices: List<Choice>,
        val seen: Boolean = false,
        val contact: com.kingzcheung.xime.glide.GlideEndpoints? = null,
    )

    @Volatile var entry: Entry? = null

    fun clear() { entry = null }

    /** 首选之后插进备选；不是这一笔的输入、不是第一页、方案或输入框换了时原样返回。 */
    fun inject(
        base: CandidateTransformResult?,
        inputText: String,
        engineCandidates: List<RimeCandidate>,
        firstPage: Boolean,
        schema: String,
        session: Long,
        preedit: String = "",
    ): CandidateTransformResult? {
        val current = entry ?: return base
        if (current.schema != schema || current.session != session) { entry = null; return base }
        // 部分选词后原始编码可能不变，但候选只对应后缀，不能再用整笔备选替换。
        if (preedit.any { it.code >= 0x3400 } && preedit.codePoints().anyMatch(Character::isIdeographic)) {
            clear()
            return base
        }
        if (current.input != inputText) {
            if (current.seen) entry = null
            return base
        }
        if (!current.seen) entry = current.copy(seen = true)
        if (!firstPage) return base
        val candidates = base?.candidates ?: engineCandidates
        if (candidates.isEmpty()) return base
        val actions = base?.actions?.takeIf { it.size == candidates.size } ?: candidates.indices.map(CandidateAction::engine)
        val shown = candidates.mapTo(HashSet()) { it.text }
        val extra = current.choices.filter { it.text.isNotEmpty() && shown.add(it.text) }
        if (extra.isEmpty()) return base
        return CandidateTransformResult(
            candidates.take(1) + extra.map { RimeCandidate(it.text, "") } + candidates.drop(1),
            actions.take(1) + extra.map { CandidateAction.glide(it.text, it.input) } + actions.drop(1),
        )
    }

    /** 预览来自独立会话。换码后实际候选可能重排，必须按点中的文字和新版本选词。 */
    fun select(
        snapshot: CandidateState, index: Int, schema: String, session: Long,
        edit: (Entry, Choice) -> RimeProcessResult?,
        selectCandidate: (Int, Long) -> RimeProcessResult?,
        refresh: () -> Unit,
    ): RimeProcessResult? {
        val current = entry ?: return null
        if (!current.seen || current.input != snapshot.inputText ||
            current.schema != schema || current.session != session) return null
        val action = snapshot.candidateActions.getOrNull(index) ?: return null
        val text = snapshot.candidates.getOrNull(index) ?: return null
        if (action.commitText != text || text.isEmpty()) return null
        val choice = current.choices.firstOrNull { it.input == action.glideInput && it.text == text } ?: return null
        val edited = edit(current, choice) ?: return null
        if (edited.inputText == choice.input) {
            val actual = edited.candidates.indexOfFirst { it.text == text }
            if (actual >= 0) selectCandidate(actual, edited.engineRevision)?.let { return it }
        }
        // 预览已经失效或引擎拒选，绝不能改选别的词，也不能清掉未选完的后缀。
        if (entry === current) clear()
        refresh()
        return null
    }

    companion object {
        /** 首选之外最多给几个：每个都要在独立会话里预览一次，抬手到出字会多等一点。 */
        const val MAX = 2
        /** 低置信度滑行时多给备选读法，方便用户直接点选修正而不必整词重打。 */
        const val LOW_CONFIDENCE_MAX = 4

        /** 这一笔的编码插在光标处：输入不空、末尾不是分隔符时先补一个 '（与逐键打入时相同）。 */
        fun inserted(input: String, caret: Int, code: String): Pair<String, Int> {
            val at = caret.coerceIn(0, input.length)
            val separator = if (input.isNotEmpty() && input.last() != '\'') "'" else ""
            return input.substring(0, at) + separator + code + input.substring(at) to at + separator.length + code.length
        }
    }
}
