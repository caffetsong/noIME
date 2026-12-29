package com.kingzcheung.xime.speech

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.text.Normalizer

// speech-arch-1214: 听写和字幕不再用这个把关（改成逐处证据融合 EvidenceFusion + 调度 SpeechPlanner）。现在只剩
// 千问精修（ThirdPassGate：录音转文字）还在用；那条路换成融合后删掉这个文件。Region / diffRegions 在 SpeechAlignment.kt。
/**
 * 二次校正把关：第二遍（SenseVoice / X-ASR）只在不破坏首遍有效英文词且改动的汉字通过词组模型检查时替换第一遍。
 *
 * 两遍文字按字（ASCII 英文按词）对齐，逐处看第二遍改了什么：
 * - 首遍已有有效英文词时，拦截第二遍将其消成中文谐音、截短缺字母或粘连成一个生造词；已知词典升级（如 why fi → WiFi）放行。
 * - 同样字数、只改汉字的地方，在左右各 [CONTEXT] 个字的上下文里，用九键词组模型（词三元）打分：
 *   第二遍多出模型没见过的词，或分数明显低于第一遍（超过 [MARGIN]），该处换回第一遍；词组模型未安装时跳过打分，英文保护仍生效。
 */
internal class SecondPassGate(
    private val model: WordLanguageModel?,
    private val enWords: Set<String> = emptySet(),
    private val userWords: () -> Collection<String> = { emptyList() },
) {
    /**
     * 第二遍文字，被否决的改动换回第一遍的字。[useLm] = false：第二遍已按声音逐处裁决过（[AcousticFusion]），
     * 这里只做英文保护，不再用词组模型打分（2026-12-13 公开 8,923 句：词组模型分不出口语分歧哪边对）。
     */
    fun merge(first: String, second: String, useLm: Boolean = true): String {
        if (first.isBlank() || second.isBlank()) return second
        val f = speechUnits(first); val s = speechUnits(second)
        val changes = diffRegions(f.keys, s.keys)
        if (changes.isEmpty()) return second
        val words by lazy(LazyThreadSafetyMode.NONE) { userWords() }
        val keepFirst = changes.filter { r -> !acceptSecond(f, s, r, words, useLm) }
        if (keepFirst.isEmpty()) return second
        val out = StringBuilder(); var pos = 0
        for (r in keepFirst) {
            val (a0, a1) = if (r.s1 > r.s0) s.start[r.s0] to s.end[r.s1 - 1]
                else (if (r.s0 < s.start.size) s.start[r.s0] else trailingMarkStart(second)).let { it to it }
            out.append(second, pos, a0)
            if (r.f1 > r.f0) {
                val replacement = first.substring(f.start[r.f0], f.end[r.f1 - 1])
                if (out.isNotEmpty() && replacement.isNotEmpty() && isAsciiAlpha(out.last()) && isAsciiAlpha(replacement.first())) {
                    out.append(' ')
                }
                out.append(replacement)
                if (replacement.isNotEmpty() && a1 < second.length && isAsciiAlpha(replacement.last()) && isAsciiAlpha(second[a1])) {
                    out.append(' ')
                }
            }
            pos = a1
        }
        out.append(second, pos, second.length)
        return out.toString()
    }

    private fun acceptSecond(f: SpeechUnits, s: SpeechUnits, r: Region, words: Collection<String>, useLm: Boolean): Boolean {
        val firstSpan = f.keys.subList(r.f0, r.f1); val secondSpan = s.keys.subList(r.s0, r.s1)
        if ((firstSpan + secondSpan).any(::isLatinWord)) {
            if (!acceptEnglishSpan(firstSpan, secondSpan, s.raw.subList(r.s0, r.s1))) return false
        }
        // 数字（SenseVoice 的数字转写）、英文（已通过上面保护）：没有可比的词组模型词，信第二遍。
        if ((firstSpan + secondSpan).any { !isHan(it) }) return true
        // 增字、漏字：字数听第二遍的（离线模型数字数比流式准；只比同样字数的写法）。
        if (firstSpan.size != secondSpan.size) return true
        val lm = (if (useLm) model else null) ?: return true
        val left = s.keys.subList(maxOf(0, r.s0 - CONTEXT), r.s0).filter(::isHan).joinToString("")
        val right = s.keys.subList(r.s1, minOf(s.keys.size, r.s1 + CONTEXT)).filter(::isHan).joinToString("")
        val second = left + secondSpan.joinToString("") + right
        val first = left + firstSpan.joinToString("") + right
        if (words.any { it in second && it !in first }) return true
        val a = score(lm, second)
        val b = score(lm, first)
        return a.unseen <= b.unseen && a.logp >= b.logp - MARGIN
    }

    private fun acceptEnglishSpan(
        firstSpan: List<String>,
        secondSpan: List<String>,
        secondRaw: List<String>,
    ): Boolean {
        val fw = dedupAdjacent(firstSpan.filter(::isLatinWord))
        if (fw.isEmpty()) return true
        val sw = dedupAdjacent(secondSpan.filter(::isLatinWord))
        val fwSig = fw.filter { it.length >= 3 }
        if (fwSig.isEmpty()) return true

        val l1 = fw.sumOf { it.length }
        val l2 = sw.sumOf { it.length }
        val fwKnown = fwSig.filter { it in enWords }
        val swKnown = sw.filter { it in enWords }

        // 1. 首遍有可信英文词，第二遍把它抹成纯汉字或删空（如 tony → 托尼、logo → 勒工）
        if (sw.isEmpty()) {
            return !(fwKnown.isNotEmpty() || fw.any { it.length >= 4 })
        }

        // 2. 第二遍全部落在已知英文词表内：放行合法词表修正（why fi → WiFi / tiving → Computer），只拦整词缺失与前缀截断
        val allSwKnown = enWords.isNotEmpty() && sw.all { it in enWords }
        if (allSwKnown) {
            if (fw.size == 1 && sw.size == 1 && fw[0] != sw[0] && l1 >= 5 && l2 * 2 <= l1 &&
                (fw[0].startsWith(sw[0]) || fw[0] in enWords)
            ) return false
            if (fwKnown.size >= 2 && sw.size < fw.size && l2 * 4 < l1 * 3 && fwKnown.all { it.length >= 4 }) {
                return false
            }
            return true
        }

        // 3. 多词英文粘连成一个生造单 token（Gemini Claude → Germanymanclo / senior to support → snitosup）
        if (fw.size >= 2 && sw.size == 1 && (fwSig.size >= 2 || l1 >= 7)) return false

        // 4. 第二遍含未知 token 时：禁止把已知英文词改短或改残（codex → Cex / codeex / normal → nmal / enjoy → enjo）
        val properCamelUpgrade = secondRaw.any(::isTrueCamelName) && l2 > l1
        if (fwKnown.isNotEmpty()) {
            if (l2 < l1) return false
            if (swKnown.size < fwKnown.size && !properCamelUpgrade) return false
        } else if (l2 * 4 < l1 * 3 && l1 >= 5 && !properCamelUpgrade) {
            return false
        }
        return true
    }

    internal class Score(val logp: Double, val unseen: Int)

    /** 最好分词下的对数概率（词三元，按前两个词为状态的束搜索）和其中没见过的字数。 */
    internal fun score(text: String): Score = score(checkNotNull(model) { "未加载词组模型" }, text)

    private fun score(lm: WordLanguageModel, text: String): Score {
        val n = text.length
        if (n == 0) return Score(0.0, 0)
        val ids = HashMap<String, Int>()
        fun id(w: String) = ids.getOrPut(w) { lm.id(w) }
        // state = (word before last, last word); START marks the beginning of the window.
        val states = Array(n + 1) { HashMap<Long, DoubleArray>() }
        states[0][pack(START, START)] = doubleArrayOf(0.0, 0.0)
        for (i in 0 until n) {
            val here = states[i]
            if (here.isEmpty()) continue
            val best = here.entries.sortedByDescending { it.value[0] }.take(BEAM)
            for (len in 1..minOf(MAX_WORD, n - i)) {
                val w = id(text.substring(i, i + len))
                if (w < 0 && len > 1) continue
                for ((key, v) in best) {
                    val h2 = (key ushr 32).toInt(); val h1 = key.toInt()
                    val lp = when {
                        h1 == START -> lm.unigram(w)
                        h2 == START -> lm.bigram(h1, w)
                        else -> lm.trigram(h2, h1, w)
                    } + if (w < 0) UNSEEN_PENALTY else 0.0
                    val next = pack(h1, w)
                    val total = v[0] + lp
                    val old = states[i + len][next]
                    if (old == null || total > old[0]) states[i + len][next] = doubleArrayOf(total, v[1] + if (w < 0) 1 else 0)
                }
            }
        }
        val end = states[n].values.maxByOrNull { it[0] } ?: return Score(-1e9, n)
        return Score(end[0], end[1].toInt())
    }

    private fun pack(h2: Int, h1: Int) = (h2.toLong() shl 32) or (h1.toLong() and 0xffffffffL)

    companion object {
        /** 上下文字数和分数余量：2026-12-10 基于公开+混输+噪声+自录集合重校准（原 0.0 会误杀纯中文正确声学修正）。 */
        const val CONTEXT = 4
        const val MARGIN = 6.0
        private const val BEAM = 4
        private const val MAX_WORD = 6
        private const val UNSEEN_PENALTY = -4.0
        private const val START = -2
        private val EN_ASSET_WORD_REGEX = Regex("[A-Za-z]+")

        @Volatile private var cached: Pair<String, SecondPassGate>? = null
        @Volatile private var cachedEnWords: Set<String>? = null

        internal fun loadAssetEnWords(assets: AssetManager): Set<String> {
            cachedEnWords?.let { return it }
            val out = HashSet<String>(16384)
            runCatching {
                assets.open("english.txt").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val trimmed = line.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                        val word = trimmed.substringBefore('\t').substringBefore(' ').trim().lowercase()
                        if (word.isNotEmpty() && word.all(::isAsciiAlpha)) out.add(word)
                    }
                }
            }
            runCatching {
                val files = assets.list("cell_dictionaries") ?: emptyArray()
                for (name in files) {
                    if (!name.endsWith(".en.txt")) continue
                    assets.open("cell_dictionaries/$name").bufferedReader().useLines { lines ->
                        for (line in lines) {
                            for (m in EN_ASSET_WORD_REGEX.findAll(line)) {
                                out.add(m.value.lowercase())
                            }
                        }
                    }
                }
            }
            return out.also { cachedEnWords = it }
        }

        /** rime/t9_ngram.lm（九键词组模型，完整或精简版）；没装或读不了时为 null，二次校正照旧。 */
        fun forFiles(filesDir: File): SecondPassGate? {
            val file = File(filesDir, "rime/t9_ngram.lm")
            if (!file.isFile) return null
            val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            cached?.let { if (it.first == key) return it.second }
            return runCatching { SecondPassGate(WordNgram.open(file)) { VoiceWords.forFiles(filesDir).map { it.text } } }.getOrNull()?.also { cached = key to it }
        }

        /** 始终返回把关器：即使未安装九键词组模型，仍保留首遍英文词与词表保护。 */
        fun forContext(context: Context): SecondPassGate {
            val filesDir = context.filesDir
            val enWords = loadAssetEnWords(context.assets)
            val file = File(filesDir, "rime/t9_ngram.lm")
            val userWordsProvider: () -> Collection<String> = { VoiceWords.forFiles(filesDir).map { it.text } }
            if (!file.isFile) return SecondPassGate(null, enWords, userWordsProvider)
            val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}:en=${enWords.size}"
            cached?.let { if (it.first == key) return it.second }
            val lm = runCatching { WordNgram.open(file) }.getOrNull()
            return SecondPassGate(lm, enWords, userWordsProvider).also {
                if (lm != null) cached = key to it
            }
        }
    }
}

/** Letters/digits of [text] (NFKC, lower case; ASCII English words kept atomic) with their [start, end) slice in [text]. */
internal class SpeechUnits(val keys: List<String>, val start: IntArray, val end: IntArray, val raw: List<String>)

private fun isAsciiAlpha(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'

internal fun speechUnits(text: String): SpeechUnits {
    val keys = ArrayList<String>(text.length)
    val start = ArrayList<Int>(text.length)
    val end = ArrayList<Int>(text.length)
    val raw = ArrayList<String>(text.length)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val width = Character.charCount(cp)
        val k = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKC).lowercase()
        if (k.isNotEmpty() && Character.isLetterOrDigit(k.codePointAt(0))) {
            if (k.length == 1 && k[0] in 'a'..'z') {
                var j = i + width
                while (j < text.length) {
                    val ncp = text.codePointAt(j)
                    val nw = Character.charCount(ncp)
                    val nk = Normalizer.normalize(String(Character.toChars(ncp)), Normalizer.Form.NFKC).lowercase()
                    if (nk.length == 1 && nk[0] in 'a'..'z') j += nw else break
                }
                val rawTok = text.substring(i, j)
                keys.add(Normalizer.normalize(rawTok, Normalizer.Form.NFKC).lowercase())
                start.add(i); end.add(j); raw.add(rawTok)
                i = j
                continue
            } else {
                keys.add(k); start.add(i); end.add(i + width); raw.add(text.substring(i, i + width))
            }
        }
        i += width
    }
    return SpeechUnits(keys, start.toIntArray(), end.toIntArray(), raw)
}

private fun isHan(unit: String): Boolean = unit.length == 1 && unit[0] in '㐀'..'鿿'
private fun isLatinWord(unit: String): Boolean = unit.isNotEmpty() && unit.all { it in 'a'..'z' }
private fun isTrueCamelName(tok: String): Boolean =
    tok.length >= 4 && tok[0] in 'A'..'Z' && tok.any { it in 'a'..'z' } && tok.drop(1).any { it in 'A'..'Z' }

private fun dedupAdjacent(list: List<String>): List<String> {
    if (list.size <= 1) return list
    val out = ArrayList<String>(list.size)
    for (item in list) if (out.isEmpty() || out.last() != item) out.add(item)
    return out
}

/** Index of the first trailing sentence mark, so an insertion at the very end goes before 「。」. */
internal fun trailingMarkStart(text: String): Int {
    var end = text.length
    while (end > 0 && (text[end - 1] in "，。？！、；：,.?!;: ")) end--
    return end
}
