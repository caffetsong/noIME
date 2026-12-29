package com.kingzcheung.xime.association

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * 直接上屏的语言（英文、西德法意俄越马来韩）候选里的表情（12-14：中文候选有表情，别的语言没有，「中文有的英文没有」）。
 * 规矩同中文（KeyboardInputPreferences.candidateEmoji，同一个开关「候选里的表情」，默认开）：整个候选最多一个表情、
 * 最早排第三（打的原词、第一个补全词、表情）。
 *
 * 表：assets/emoji/emoji_candidates_<语言>.tsv（tools/emoji/build_emoji_candidates.py，Unicode CLDR 表情读名）。
 * 只认表情读名正好是这个词的（dog → 🐕、pizza → 🍕），不认关键词：关键词里 that、at、work 都挂着表情，出来只会乱。
 */
internal object DirectWordEmoji {
    private val tables = ConcurrentHashMap<String, Map<String, String>>()

    fun table(context: Context, language: String): Map<String, String> = tables.getOrPut(language) {
        runCatching {
            context.assets.open("emoji/emoji_candidates_$language.tsv").bufferedReader().useLines { lines ->
                lines.mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * 打的词（或第一个补全词）有表情时，把它插在第三个（[words] 的第二个，前面还有打的原词）。已经有这个表情、
     * 或 [words] 里已经有别的表情时不再加（最多一个）。
     */
    fun insert(words: List<String>, typed: String, table: Map<String, String>, limit: Int): List<String> {
        if (table.isEmpty() || typed.isEmpty() || limit <= 0) return words
        val emoji = table[typed.lowercase()] ?: words.firstOrNull()?.let { table[it.lowercase()] } ?: return words
        if (words.any { it == emoji || isEmoji(it) }) return words
        val at = minOf(1, words.size)
        return (words.take(at) + emoji + words.drop(at)).take(limit)
    }

    private fun isEmoji(text: String): Boolean = text.isNotEmpty() && text.none { it.isLetterOrDigit() }
}
