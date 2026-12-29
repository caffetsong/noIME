package com.kingzcheung.xime.association

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 不走引擎的直接输入（英文、法德西意俄越马来等）的拼错纠正，开关「拼错时给正确的词」（12-14 起默认开）。
 *
 * 纠错原则（12-14，所有语言、所有布局一套，见 /mnt/project-files/en-typo-distance-1214/纠错原则.md）：
 * 1. 打的本身成立就排第一；纠正只进候选栏、点了才换，空格和上屏都不变。
 * 2. 一个分数：手滑成这样的代价 + 这个词放在上文里的代价，单位都是 nat，越小越前。
 * 3. 手滑代价只看手指在这块键盘上怎么滑：按偏按两个键在屏幕上的实际距离（落点二维高斯，越近越便宜，封顶 = 按错远处的键），
 *    另有按反、漏按、多按、双字母多一个少一个、漏空格（thankyou → thank you）。键盘长什么样量什么样，不写死键位表。
 * 4. 词的代价只看语言：有上文模型用上文（英文双词表 -ln P(词|前一个词)），没有就按词频排名估。
 *
 * 打了 [MIN_LENGTH] 个字母以上就找；打的本身是词时只给比它更可能的改正（ot → of，见 [scored]）。还能补全时（thr 能补成 three、through）改正词和补全词放在一起，
 * 按同一个分数排（[merge]）：thr 更可能是按偏打错的 the，就排在 three 前面（12-14 审计：原来只要还能补全就一个改正都不给，
 * thr、tou、fot、witn、ans 都拿不到 the、you、for、with、and；两个字母的 ot 也拿不到 of）。
 */
internal object TypoCorrection {
    const val MIN_LENGTH = 2
    private const val MAX_LENGTH = 24
    /**
     * 每次最多给几个纠正。12-14 平板 gi7：2 个时 ot 只给 to、it（对调、正左右按偏都比斜着的 t→f 便宜），of 排第三被截掉。
     * 改 3 个（英文 1000 常用词按偏，真代码 + 双词表，平板键位）：非词按偏前 5 有目标 99.0→99.6%，真词按偏前 5 28.0→29.0%；
     * 打对的整词候选栏前 6 有变化 2.4% 不变，打一半（一半本身是词）目标不在前 6 47.2→47.3%。4 个只再多 0.0–0.2 点。
     */
    const val LIMIT = 3

    /** 前一个词 + 这个词的代价 -ln P(词|前词)，单位 nat；[previous] 为空时只看这个词本身。词都是小写、去撇号。 */
    fun interface Context {
        fun cost(previous: String?, word: String): Float
    }

    /** 两个键中心在屏幕上的距离（单位：键宽）；不在键盘上为 null。 */
    fun interface KeyDistance {
        fun distance(a: Char, b: Char): Float?
    }

    /** 手机 QWERTY 键位（第二排右移半键、第三排右移一键半）；还没量到真键盘时用。 */
    private val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val rowOffset = floatArrayOf(0f, 0.5f, 1.5f)
    /** 韩文两벌식的字母键和 QWERTY 同一格（ㅂ 在 q、ㅁ 在 a、ㅋ 在 z），还没量到韩文键盘时按这个算距离。 */
    private val dubeolsikRows = listOf("ㅂㅈㄷㄱㅅㅛㅕㅑㅐㅔ", "ㅁㄴㅇㄹㅎㅗㅓㅏㅣ", "ㅋㅌㅊㅍㅠㅜㅡ")
    private val positions: Map<Char, Pair<Float, Float>> = buildMap {
        for (grid in listOf(rows, dubeolsikRows))
            grid.forEachIndexed { row, letters -> letters.forEachIndexed { col, c -> put(c, (col + rowOffset[row]) to row.toFloat()) } }
    }
    private const val NEAR = 1.6f
    /** 手机键盘一行比一个键宽高：行距约 1.35 个键宽（Gboard、CyIME 竖屏截图实量 1.3–1.45）。 */
    internal const val ROW_PITCH = 1.35f

    /** 还没量到真键盘时的距离：上面的 QWERTY，行距按 [ROW_PITCH]。m–n 正左右挨着 = 1.0；f–t 斜着隔一行 ≈ 1.44。 */
    val QWERTY = KeyDistance { a, b ->
        val pa = positions[a]
        val pb = positions[b]
        if (pa == null || pb == null) null else {
            val dx = pa.first - pb.first
            val dy = (pa.second - pb.second) * ROW_PITCH
            sqrt(dx * dx + dy * dy)
        }
    }

    /** 网格上算不算邻键（只给 [edits] 的改动种类用）。 */
    internal fun near(a: Char, b: Char): Boolean {
        if (a == b) return false
        val pa = positions[a] ?: return false
        val pb = positions[b] ?: return false
        val dx = pa.first - pb.first
        val dy = pa.second - pb.second
        return dx * dx + dy * dy <= NEAR * NEAR
    }

    /**
     * 改动的种类：0 = 打反、按到旁边的键、双字母少打或多打一个（helo → hello、helllo → hello）；
     * 1 = 漏一个、多一个字母；2 = 按错不相邻的键。
     */
    internal fun edits(typed: String, alphabet: String): Map<String, Int> =
        weightedEdits(typed, alphabet, QWERTY).mapValues { it.value.kind }

    /** 一处改动：[kind] 同 [edits]；[cost] 是这处改动的代价 -ln P(打成这样|本来的词)，单位 nat。 */
    internal data class Edit(val kind: Int, val cost: Double)

    /** 按偏的代价：落点按二维高斯散开（标准差 [TOUCH_SIGMA] 个键宽），按距离平方涨，最多和按错远处的键一样。 */
    internal fun slipCost(distance: Float?): Double =
        if (distance == null || distance <= 0f) FAR_KEY
        else min(FAR_KEY, SLIP_BASE + distance.toDouble() * distance / (2 * TOUCH_SIGMA * TOUCH_SIGMA))

    internal fun weightedEdits(typed: String, alphabet: String, keys: KeyDistance): Map<String, Edit> {
        val out = HashMap<String, Edit>(typed.length * (alphabet.length * 2 + 2))
        fun put(variant: String, edit: Edit) {
            if (variant.isEmpty() || variant == typed) return
            val old = out[variant]
            if (old == null || edit.cost < old.cost) out[variant] = edit
        }
        for (i in typed.indices) {
            val doubled = (i > 0 && typed[i - 1] == typed[i]) || (i + 1 < typed.length && typed[i + 1] == typed[i])
            put(typed.removeRange(i, i + 1), if (doubled) Edit(0, SWAP_OR_DOUBLE) else Edit(1, MISS_OR_EXTRA))
            if (i + 1 < typed.length && typed[i] != typed[i + 1])
                put(typed.substring(0, i) + typed[i + 1] + typed[i] + typed.substring(i + 2), Edit(0, SWAP_OR_DOUBLE))
            for (c in alphabet) if (c != typed[i])
                // 打的是 typed[i]，本来想按的是 c：代价看这两个键离多远。
                put(typed.substring(0, i) + c + typed.substring(i + 1),
                    Edit(if (near(typed[i], c)) 0 else 2, slipCost(keys.distance(typed[i], c))))
        }
        for (i in 0..typed.length) for (c in alphabet) {
            val doubling = (i > 0 && typed[i - 1] == c) || (i < typed.length && typed[i] == c)
            put(typed.substring(0, i) + c + typed.substring(i), if (doubling) Edit(0, SWAP_OR_DOUBLE) else Edit(1, MISS_OR_EXTRA))
        }
        return out
    }

    /** 没有上文模型时这个词本身的代价：按词频排名估（齐夫定律，-ln P 约等于 ln 排名 + 常数）。 */
    internal fun rankCost(rank: Int): Double = ln(rank + 10.0)

    /*
     * 各种改动的代价（nat）。按偏的落点标准差 [TOUCH_SIGMA] 是假设（手机上落点散开约半个键宽），不拿评测集调；
     * 其余在 Brown 语料一半句子 + codespell 真实拼错一半上定，另一半只用来报数，见 en-typo-distance-1214/README.md。
     */
    internal const val SWAP_OR_DOUBLE = 2.0
    internal const val SLIP_BASE = 0.0
    internal const val TOUCH_SIGMA = 0.45
    internal const val MISS_OR_EXTRA = 5.5
    internal const val FAR_KEY = 9.5
    /** 漏了两个词中间的空格（thankyou）的代价。 */
    internal const val MISSING_SPACE = 0.5

    /** 双词表用的写法：小写、去撇号（I'm → im）；不是纯英文字母时为 null（当没有前词）。 */
    internal fun contextKey(word: String?): String? = word?.lowercase()?.replace("'", "")?.replace("’", "")
        ?.takeIf { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }

    /**
     * [typed]（已转小写、去重音）不是词时，从 [rank] 查得到的变体里挑最多 [limit] 个纠正，按分数从好到差返回词表里的写法。
     * [rank] 返回 null 表示不是词，否则是这个词的写法和词频排名（0 最常用）；排名超过 [maxRank] 的冷门词不拿来纠正。
     *
     * [completes]：打的字母还能补全成别的词（多半是还没打完，hel → help）。这时不纠正：
     * 打到一半时候选都以打的字母开头，不夹 he 这类改了前缀的词。补全不出任何词时才找纠正。
     *
     * [keys]：这块键盘上键的距离（[com.kingzcheung.xime.keyboard.LiveLetterKeys] 实测，没量到用 [QWERTY]）。
     * [context] 不为空时按上文模型排（[previous] 是光标前紧挨着的那个词，可以为空）；[splits] 为真时也给拆成两个词的写法。
     */
    fun corrections(typed: String, alphabet: String, completes: Boolean, limit: Int = LIMIT, maxRank: Int = Int.MAX_VALUE,
        previous: String? = null, context: Context? = null, splits: Boolean = false, keys: KeyDistance = QWERTY,
        singleLetterWords: Set<String> = ENGLISH_SINGLE_LETTER_WORDS, rank: (String) -> Pair<String, Int>?): List<String> =
        if (completes) emptyList()
        else scored(typed, alphabet, limit, maxRank, previous, context, splits, keys, singleLetterWords, rank).map { it.first }

    /**
     * 同 [corrections]，带分数（nat，小的在前），给要和补全词一起排的地方（[merge]）。
     * 打的本身是词时，只给比「就是想打这个词」更可能的改正：改正的分数要小于打的这个词自己的代价（12-14 平板：ot 是词表里
     * 第 5270 个词，以前因此一个改正都不给，of 出不来）。打的词照旧排第一（候选栏第一个是原词），改正只进候选栏。
     */
    fun scored(typed: String, alphabet: String, limit: Int = LIMIT, maxRank: Int = Int.MAX_VALUE,
        previous: String? = null, context: Context? = null, splits: Boolean = false, keys: KeyDistance = QWERTY,
        singleLetterWords: Set<String> = ENGLISH_SINGLE_LETTER_WORDS, rank: (String) -> Pair<String, Int>?): List<Pair<String, Double>> {
        if (typed.length !in MIN_LENGTH..MAX_LENGTH || typed.any { !it.isLetter() } || limit <= 0) return emptyList()
        val before = contextKey(previous)
        fun wordCost(word: String, r: Int): Double = context?.cost(before, word.lowercase())?.toDouble() ?: rankCost(r)
        val own = rank(typed)?.let { (word, r) -> wordCost(word, r) }
        val single = weightedEdits(typed, alphabet, keys).mapNotNull { (variant, edit) ->
            rank(variant)?.takeIf { it.second <= maxRank }?.let { (word, r) -> word to edit.cost + wordCost(word, r) }
        }
        val split = if (splits) splitScores(typed, maxRank, before, context, singleLetterWords, rank) else emptyList()
        return (single + split).groupBy { it.first.lowercase() }.map { (_, same) -> same.minBy { it.second } }
            .filter { own == null || it.second < own }.sortedBy { it.second }.take(limit)
    }

    /**
     * 补全词和改正词放在一起排：补全词没有改动，分数就是这个词本身的代价 [wordCost]（和改正词同一个函数：有上文用上文，
     * 没有用词频）；改正词按 [scored] 的分数插进去。补全词彼此的先后不变（照词表），只决定改正词插在哪。
     * 两边重复的词只留一个。[wordCost] 返回 null（算不出）的补全词当排在所有改正词前面。
     */
    fun merge(completions: List<String>, fixes: List<Pair<String, Double>>, limit: Int, wordCost: (String) -> Double?): List<String> {
        if (fixes.isEmpty()) return completions.take(limit)
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()
        fun add(word: String) { if (out.size < limit && seen.add(word.lowercase())) out += word }
        var next = 0
        for (word in completions) {
            val cost = wordCost(word)
            while (next < fixes.size && cost != null && fixes[next].second < cost) add(fixes[next++].first)
            add(word)
        }
        while (next < fixes.size) add(fixes[next++].first)
        return out
    }

    /**
     * 漏了空格的两个词（thankyou → thank you、ofthe → of the）：每个切点两边都是词表里的词才算，单个字母只认 a 和 i。
     * 分数和单个词的纠正同一个尺度：漏空格的代价 + 两个词的代价（第二个词接在第一个词后面）。
     */
    private fun splitScores(typed: String, maxRank: Int, before: String?, context: Context?, singles: Set<String>,
        rank: (String) -> Pair<String, Int>?): List<Pair<String, Double>> {
        val out = ArrayList<Pair<String, Double>>()
        for (cut in 1 until typed.length) {
            val head = typed.substring(0, cut)
            val tail = typed.substring(cut)
            if (!wordPart(head, singles) || !wordPart(tail, singles)) continue
            val (a, ra) = rank(head)?.takeIf { it.second <= maxRank } ?: continue
            val (b, rb) = rank(tail)?.takeIf { it.second <= maxRank } ?: continue
            val score = MISSING_SPACE + if (context == null) rankCost(ra) + rankCost(rb)
                else context.cost(before, a.lowercase()).toDouble() + context.cost(a.lowercase(), b.lowercase())
            out += "$a $b" to score
        }
        return out
    }

    private fun wordPart(part: String, singles: Set<String>): Boolean = part.length > 1 || part in singles

    /** 英文里能单独成词的单个字母；别的语言从自己词表的常用词里取（法语 à y、西语 y o、俄语 и в с к о у я）。 */
    val ENGLISH_SINGLE_LETTER_WORDS = setOf("a", "i")
}
