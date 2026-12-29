package com.kingzcheung.xime.association

import android.content.Context
import com.kingzcheung.xime.util.FileLogger

/**
 * 联想记下的「上一个词 → 紧接着上屏的词」（[TypedPhraseTable]，12-02 起一直在记）以前只用来出上屏后的联想，
 * 打字排候选从来不读（用户 12-21「我联想里面有9万条…学了十万条 还是巨他妈笨 没用 无效学习」，待办 A144）。
 * 打字现在按「前面的字」记选过的词（jni/librime-t9/src/learned_context.h），记的正是同一件事，但从装上那天
 * 才开始攒。这里在升级后把联想已有的那张表数进去一次，之后两边各记各的。联想分不出那次是手动选的还是首选直接
 * 上屏的，引擎一律按直接上屏算（一次 0.1）。云端模拟打字（九键，四种语料各 500 句当历史、再打 8270 段）首选：
 * 不数多对 31、多错 4，数进去多对 43、多错 7，一直都记着的话多对 62、多错 11。
 *
 * 只读联想的记录，不删不改。只数一次：数过以后打字自己会记每次上屏，再数就重了。字接字那两张表
 *（[UserNgramCache] 的 bigram / trigram）不是按词记的，数不进去。
 */
object TypedPhrasePlaces {
    private const val TAG = "TypedPhrasePlaces"
    private const val PREFS = "typed_phrase_places"
    private const val COUNTED = "counted"
    /** 一次交给引擎这么多行：引擎数的时候占着输入锁，分开交，中间能照常打字。 */
    internal const val ROWS_AT_ONCE = 500
    /** 前面只知道一个字时，再往前是什么不知道（learned_context.h 的 kUnknownBefore）。 */
    private const val UNKNOWN_BEFORE = '\u001a'

    /**
     * 引擎要的行「前面的字 TAB 词 TAB 次数」，次数多的在前（引擎只给最常打的开新位置，见 jni/librime-t9/src/context_brought.h）。
     *
     * 一次上屏会同时记「明天 → 开会」和「我们明天 → 开会」两条（前一个词、前两个词），打字那边两条落在同一个
     * 位置（只看前面两个字），都数就重了：上文更短的那条在，就不数长的那条。
     */
    internal fun rows(entries: List<PersonalContinuation>): List<String> {
        val known = entries.mapTo(HashSet()) { it.context to it.text }
        return entries.asSequence()
            .filter { it.count > 0 && TypedPhraseTable.learns(it.context, it.text) }
            .filter { entry ->
                val length = entry.context.codePointCount(0, entry.context.length)
                (2 until length).none { keep ->
                    val shorter = entry.context.substring(entry.context.offsetByCodePoints(0, length - keep))
                    (shorter to entry.text) in known
                }
            }
            .sortedWith(compareByDescending<PersonalContinuation> { it.count }.thenBy { it.context }.thenBy { it.text })
            .map { entry ->
                val before = if (entry.context.codePointCount(0, entry.context.length) < 2) "$UNKNOWN_BEFORE${entry.context}"
                else entry.context
                "$before\t${entry.text}\t${entry.count}"
            }
            .toList()
    }

    /**
     * 把 [rows] 分批交给 [count]（[com.kingzcheung.xime.rime.RimeEngine.learnContext]：数了几行，-1 是现在数不了）。
     * 第一批数成了就调 [markCounted]，后面的批次中途断了也不重来：宁可少数，不能数两遍。
     * 返回一共数了几行；-1 是一行也没数、下次再来。
     */
    internal fun bring(rows: List<String>, count: (String) -> Int, markCounted: () -> Unit): Int {
        if (rows.isEmpty()) {
            markCounted()
            return 0
        }
        var counted = 0
        for ((index, batch) in rows.chunked(ROWS_AT_ONCE).withIndex()) {
            val result = count(batch.joinToString("\n"))
            if (result < 0) return if (index == 0) -1 else counted
            if (index == 0) markCounted()
            counted += result
        }
        return counted
    }

    /** 引擎就绪后调，在后台线程上。数过就什么都不做。 */
    suspend fun bringOnce(context: Context, count: (String) -> Int) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(COUNTED, false)) return
        try {
            val rows = rows(AssociationManager.typedPhrases(app))
            val counted = bring(rows, count) { prefs.edit().putBoolean(COUNTED, true).apply() }
            // 只记条数，不记内容。
            FileLogger.w(TAG, "typed phrases counted where typing counts them: $counted of ${rows.size} rows")
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
        } catch (e: Exception) {
            FileLogger.e(TAG, "typed phrases not counted: ${e.message}", e)
        }
    }
}
