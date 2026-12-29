package com.kingzcheung.xime.service

/**
 * 英文单词方案（Rime cyime_english，字母先进组字区）的候选，和直接上屏的英文同一套（12-14 他：「中文有的英文没有」）：
 * - 补全按前一个词排：只排这一页里比打的字母长的补全词（前后词表的代价，同直接上屏英文补全重排）。
 *   打的正好是词时它不动；引擎记住的常选词（learned）位置不动；原样字母位置不动。
 * - 打的字母不是词时，改正词插在首选后面（fime → fine、thankyou → thank you）。改正词不当首选，
 *   空格照旧上屏首选（他 11-30「按空格自动改错…严格禁止」）。
 * 这里只有纯计算；读前一个词、查词表在 ImeSessionController.scheduleWordsFixes。
 */
internal object EnglishWordsCandidates {
    data class Plan(
        /** 首选就是打的这个词、后面还有别的候选：打的是个词（词库里有），不找改正词。 */
        val typedIsWord: Boolean,
        /** 可以按前一个词重排的候选位置。 */
        val movable: List<Int>,
    ) {
        val needsWork: Boolean get() = !typedIsWord || movable.size >= 2
    }

    /**
     * 上屏后出英文下一词（#101）的打法：中文键盘切的英文（ABC）、英文直接输入、英文单词方案（12-14 起）。
     * 别的拉丁语言没有前后词表，不出。
     */
    fun suggestsNextWord(asciiMode: Boolean, language: com.kingzcheung.xime.settings.InputLanguage,
        scheme: com.kingzcheung.xime.settings.InputScheme): Boolean =
        asciiMode || language == com.kingzcheung.xime.settings.InputLanguage.ENGLISH &&
            (scheme == com.kingzcheung.xime.settings.InputScheme.DIRECT || scheme == com.kingzcheung.xime.settings.InputScheme.WORDS)

    data class Rows(val texts: List<String>, val comments: List<String>, val actions: List<CandidateAction>)

    /** 打的不是纯字母时为 null（标点、数字不管）。 */
    fun plan(input: String, words: List<String>, learned: Set<String>): Plan? {
        if (input.isEmpty() || words.isEmpty() || !input.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        // 只剩原样字母一个候选时是词库没有的词。
        val typedIsWord = words[0].equals(input, ignoreCase = true) && words.size > 1
        val movable = words.indices.filter { i ->
            val w = words[i]
            w.length > input.length && w.startsWith(input, ignoreCase = true) && w.all { it.isLetter() || it == '\'' } &&
                w !in learned
        }
        return Plan(typedIsWord, movable)
    }

    /** 按 [costs]（和 [movable] 一一对应，越小越前）把可重排的位置重新填一遍；其余位置不动。返回新顺序（原位置的列表）。 */
    fun order(size: Int, movable: List<Int>, costs: List<Double>?): List<Int> {
        val order = (0 until size).toMutableList()
        if (costs == null || costs.size != movable.size) return order
        val sorted = movable.indices.sortedWith(compareBy({ costs[it] }, { it })).map { movable[it] }
        movable.forEachIndexed { slot, at -> order[at] = sorted[slot] }
        return order
    }

    /** 按 [order] 排，再把 [fixes] 里候选栏还没有的插在首选后面（点了直接上屏）。什么都没变时为 null。 */
    fun apply(words: List<String>, comments: List<String>, actions: List<CandidateAction>, order: List<Int>, fixes: List<String>): Rows? {
        val extra = fixes.filter { fix -> words.none { it.equals(fix, ignoreCase = true) } }
        if (extra.isEmpty() && order == words.indices.toList()) return null
        val picks = actions.takeIf { it.size == words.size } ?: words.indices.map(CandidateAction::engine)
        val notes = List(words.size) { comments.getOrElse(it) { "" } }
        val texts = order.map { words[it] }
        val noted = order.map { notes[it] }
        val acted = order.map { picks[it] }
        return Rows(
            texts.take(1) + extra + texts.drop(1),
            noted.take(1) + extra.map { "" } + noted.drop(1),
            acted.take(1) + extra.map { CandidateAction.plugin(it) } + acted.drop(1),
        )
    }
}
