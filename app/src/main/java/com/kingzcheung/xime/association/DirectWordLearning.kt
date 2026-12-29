package com.kingzcheung.xime.association

import android.content.Context
import kotlin.math.ln

/**
 * 直接上屏的语言（英文、西德法意俄越马来）记住用户从候选栏选过的词，下次排前面（12-14：中文引擎会学，英文等不会，
 * 「中文有的英文没有」）。和中文一样只学从候选里选的词：打的原样字母不学，所以不会学进拼错的词（不学垃圾词）。
 * 无痕模式、密码框不学（调用处判断）。
 *
 * 排序：词的代价减去 ln(1 + [BOOST] × 选过的次数)，和词频、上文代价同一个尺度（nat）。
 * [BOOST] 在 Brown 语料上按「同一篇里前面写过的词」模拟定的：一半调参，另一半报数，想打的词在前 3 个 71.6% → 74.6%，
 * 要打的字母 44.5% → 42.2%；4 以上几乎不再变，取 4（en-typo-distance-1214/eval/Learn.kt）。
 */
internal class WordPickCounts(private val limit: Int = MAX_WORDS) {
    private val counts = LinkedHashMap<String, Int>(16, 0.75f, true)

    @Synchronized fun record(word: String) {
        val key = word.lowercase()
        if (key.isEmpty() || key.length > MAX_LENGTH) return
        counts[key] = (counts[key] ?: 0) + 1
        // 超过上限时丢最久没选过的（LinkedHashMap 按访问顺序）。
        while (counts.size > limit) counts.remove(counts.keys.first())
    }

    @Synchronized fun put(word: String, count: Int) {
        val key = word.lowercase()
        if (key.isEmpty() || key.length > MAX_LENGTH || count <= 0) return
        counts[key] = count
        while (counts.size > limit) counts.remove(counts.keys.first())
    }

    @Synchronized fun count(word: String): Int = counts[word.lowercase()] ?: 0

    /** 选过的、以 [prefix] 开头（不分大小写）且不等于它的词。 */
    @Synchronized fun startingWith(prefix: String): List<String> {
        val p = prefix.lowercase()
        return counts.keys.filter { it.length > p.length && it.startsWith(p) }
    }

    @Synchronized fun remove(word: String) { counts.remove(word.lowercase()) }

    @Synchronized fun isEmpty(): Boolean = counts.isEmpty()

    @Synchronized fun encode(): String = counts.entries.joinToString("\n") { "${it.key}\t${it.value}" }

    @Synchronized fun clear() = counts.clear()

    companion object {
        const val MAX_WORDS = 3000
        private const val MAX_LENGTH = 40
        const val BOOST = 4.0

        /** 选过 [count] 次的词少多少代价（nat）。 */
        fun bonus(count: Int): Double = if (count <= 0) 0.0 else ln(1 + BOOST * count)

        fun decode(text: String, limit: Int = MAX_WORDS): WordPickCounts = WordPickCounts(limit).also { counts ->
            for (line in text.lineSequence()) {
                val tab = line.lastIndexOf('\t')
                if (tab <= 0) continue
                val n = line.substring(tab + 1).toIntOrNull() ?: continue
                counts.put(line.substring(0, tab), n.coerceIn(0, 1000))
            }
        }

        /**
         * 按「词的代价 − 学到的加成」重排 [words]（[cost] 返回 null 的排在后面，先后不变）。没有学过任何一个时原样返回。
         */
        fun rerank(words: List<String>, counts: WordPickCounts, cost: (String) -> Double?): List<String> {
            if (words.none { counts.count(it) > 0 }) return words
            return words.withIndex().sortedWith(compareBy({ (cost(it.value) ?: Double.MAX_VALUE / 2) - bonus(counts.count(it.value)) },
                { it.index })).map { it.value }
        }
    }
}

/** 每种语言一份，存在设置文件里（键 direct_word_learning_语言，随设置一起备份）。 */
internal object DirectWordLearning {
    private const val PREFIX = "direct_word_learning_"
    private fun prefs(context: Context) = com.kingzcheung.xime.settings.SettingsPreferences.getPrefsPublic(context)
    private val loaded = java.util.concurrent.ConcurrentHashMap<String, WordPickCounts>()

    fun isLearningPrefKey(key: String): Boolean = key.startsWith(PREFIX)

    /** 备份恢复或回滚后清空内存表，避免下一次选词把恢复前的旧内存表写回设置文件。 */
    fun clearCache() {
        loaded.clear()
    }

    fun counts(context: Context, language: String): WordPickCounts = loaded.getOrPut(language) {
        val text = runCatching {
            prefs(context).getString(PREFIX + language, null)
        }.getOrNull()
        if (text == null) WordPickCounts() else WordPickCounts.decode(text)
    }

    fun record(context: Context, language: String, word: String) {
        val counts = counts(context, language)
        counts.record(word)
        runCatching {
            prefs(context).edit().putString(PREFIX + language, counts.encode()).apply()
        }
    }

    /** 忘掉一个词（长按候选「忘记」）。 */
    fun forget(context: Context, language: String, word: String) {
        val counts = counts(context, language)
        counts.remove(word)
        runCatching { prefs(context).edit().putString(PREFIX + language, counts.encode()).apply() }
    }
}
