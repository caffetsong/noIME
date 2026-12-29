package com.kingzcheung.xime.speech

import java.io.File

/**
 * 语音识别参考的用户词：用户自己的词（主进程写的 [USER_FILE]：我的短语、个人词库、用户词库里常选的词，近的在前）和
 * 已启用的细胞词库。识别时给这些词加分（X-ASR 用 sherpa-onnx 原生热词）。
 *
 * 只留 2～[MAX_CHARS] 个汉字的词。九键词组模型里常见的词（单词概率高于 e^[COMMON]）去掉：模型本来就认得，
 * 加分只会把同音的常用词改错。没装九键词组模型时用随包的常见词表（[COMMON_RESOURCE]，同一条线筛出的 12,824 个词，与 Windows 同一份）。
 * 虚词开头或结尾的短语（怎么把、是这样、输入法的）也去掉：打字学到的这类短语不是名字和术语，加分后会把 他→它、呢→的，
 * 平白添 我、是、的（2026-12-07 Windows，他本人 442 段里词表改坏的 19 段有 12 段出自它们）。
 * 2026-11-15 合成语音测评（asr-lexicon-1115）：词表 300 词召回 35%→82%，对照句不变；5000 词时开始有少量误加，
 * 所以用户自己的词在前、加分高，细胞词库的词在后、加分低，各自封顶。
 */
internal object VoiceWords {
    const val USER_FILE = "voice/user_words.txt"
    /** `voice/user_words.txt` 第二列标记：用户手工添加的短语或个人词，不经虚词过滤（避免误删「张有才」「李和平」等人名）。 */
    const val MANUAL_TAG = "manual"
    const val MAX_CHARS = 6
    const val MAX_USER = 1000
    const val MAX_CELL = 3000
    /** ln P 高于这个（约百万分之六）的词算常见。输入法 −12.0、豆包 −12.9、原神 −13.2、其中 −10.4、我们 −5.6。 */
    const val COMMON = -12.0
    /** X-ASR 原生热词每字加分：用户词 2.0、细胞词库 1.5（测评 300 词 2.0 召回 137→197，2000 词 1.5 为 185，对照句无误加）。 */
    const val USER_SCORE = 2.0f
    const val CELL_SCORE = 1.5f
    /**
     * SenseVoice 解码时每个 token 的加分（[CtcHotwordSearch]）。11-15 合成语音上 λ3 召回最多，但他本人的真实听写上（2026-12-07 Windows，
     * 238 段，FireRed 转写当参照）不加词 7.27%，λ3/λ2 且常见词也加分 11.17%（改错 37→103 处），去常见词后 λ3/λ2 8.87%，λ1/λ0.5 7.18%。
     */
    const val SV_USER_LAMBDA = 1.0f
    const val SV_CELL_LAMBDA = 0.5f
    /** 加词结果的声音可能性比不加词低 e^这么多以上就不用（[CtcHotwordSearch.searchGated]）。 */
    const val SV_ACOUSTIC_GATE = 1.0f
    const val COMMON_RESOURCE = "/speech/voice-common-words.txt"

    private val bundledCommon: Set<String> by lazy {
        runCatching {
            VoiceWords::class.java.getResourceAsStream(COMMON_RESOURCE)?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toHashSet()
            }
        }.getOrNull() ?: emptySet()
    }
    private const val FUNCTION_START = "我你他她它这那是有在就要用把被给和也都很太还又再才"
    private const val FUNCTION_END = "的了呢吗吧啊么着过它他她我你这那是有在把被给得地"
    /** 虚词开头或结尾的短语（与 Windows VoiceWords.Phrase 同一张字表）。 */
    fun grammarPhrase(text: String) = text.isNotEmpty() && (text[0] in FUNCTION_START || text[text.length - 1] in FUNCTION_END)

    data class Word(val text: String, val user: Boolean)

    private fun isHan(c: Char) = c in '㐀'..'鿿'
    fun eligible(text: String) = text.length in 2..MAX_CHARS && text.all(::isHan)

    /**
     * [manual]：用户手工加的短语/个人词，优先保留且跳过虚词过滤（避免误删带「有/和/才/在」等人名）。
     * [user]：用户词库自动学到的词，重要的在前。[cell]：细胞词库的词，重要的在前。[model] 为 null 时按随包常见词表筛。
     * 同一个词只留一次（手工词 > 学到的词 > 细胞词库）。
     */
    fun select(
        user: Sequence<String>,
        cell: Sequence<String>,
        model: WordLanguageModel?,
        manual: Sequence<String> = emptySequence(),
    ): List<Word> {
        val seen = HashSet<String>()
        fun common(w: String): Boolean {
            val m = model ?: return w in bundledCommon
            val id = m.id(w)
            return id >= 0 && m.unigram(id) > COMMON
        }
        fun take(words: Sequence<String>, limit: Int, isUser: Boolean, skipGrammarFilter: Boolean = false): List<Word> =
            if (limit <= 0) emptyList()
            else words.map { it.trim() }
                .filter { eligible(it) && it !in seen && !common(it) && (skipGrammarFilter || !grammarPhrase(it)) }
                .onEach { seen.add(it) }.take(limit).map { Word(it, isUser) }.toList()
        val ownManual = take(manual, MAX_USER, isUser = true, skipGrammarFilter = true)
        val ownLearned = take(user, MAX_USER - ownManual.size, isUser = true, skipGrammarFilter = false)
        return ownManual + ownLearned + take(cell, MAX_CELL, isUser = false, skipGrammarFilter = false)
    }

    internal fun parseUserLines(lines: Iterable<String>): Pair<List<String>, List<String>> {
        val manual = ArrayList<String>()
        val learned = ArrayList<String>()
        for (raw in lines) {
            if (raw.isBlank()) continue
            val tab = raw.indexOf('\t')
            if (tab > 0 && raw.substring(tab + 1).trim() == MANUAL_TAG) manual += raw.substring(0, tab).trim()
            else learned += (if (tab > 0) raw.substring(0, tab) else raw).trim()
        }
        return manual to learned
    }

    /** sherpa-onnx 离线 transducer 的热词串（modelingUnit = "bpe"）：每行一个词，字之间空格，行尾 `:分数`。 */
    fun transducerHotwords(words: List<Word>): String = words.joinToString("\n") { w ->
        w.text.toCharArray().joinToString(" ") + " :" + (if (w.user) USER_SCORE else CELL_SCORE)
    }

    /** 用户词库学到的词最多取这么多（写进 [USER_FILE] 前）；至少选过 [MIN_COMMITS] 次。 */
    const val MAX_LEARNED = 3000
    const val MIN_COMMITS = 2

    /**
     * Rime 用户词库快照（`编码<TAB>文字<TAB>c=次数 d=权重 t=时间`）里的词：2～[MAX_CHARS] 个汉字、选过至少
     * [MIN_COMMITS] 次，最近用过的在前，同时间次数多的在前。
     */
    fun learnedWords(userdbRows: Sequence<String>): List<String> {
        val best = HashMap<String, Pair<Long, Int>>()
        for (line in userdbRows) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split('\t')
            if (cols.size < 3 || !eligible(cols[1])) continue
            var commits = 0; var tick = 0L
            for (f in cols[2].split(' ')) when {
                f.startsWith("c=") -> commits = f.substring(2).toIntOrNull() ?: 0
                f.startsWith("t=") -> tick = f.substring(2).toLongOrNull() ?: 0L
            }
            if (commits < MIN_COMMITS) continue
            val old = best[cols[1]]
            if (old == null || tick > old.first) best[cols[1]] = tick to maxOf(commits, old?.second ?: 0)
        }
        return best.entries.sortedWith(compareByDescending<Map.Entry<String, Pair<Long, Int>>> { it.value.first }
            .thenByDescending { it.value.second }.thenBy { it.key }).take(MAX_LEARNED).map { it.key }
    }

    /** Rime 词库行（`词<TAB>编码<TAB>权重`），按权重从高到低。 */
    internal fun cellWords(lines: Sequence<String>): List<String> {
        val all = lines.toList()
        val start = all.indexOfFirst { it.trimEnd() == "..." } + 1   // 没有 YAML 头时从第一行起
        val rows = ArrayList<Pair<String, Double>>()
        for (line in all.subList(start, all.size)) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split('\t')
            val weight = cols.getOrNull(2)?.trim()?.toDoubleOrNull() ?: 0.0
            if (eligible(cols[0])) rows.add(cols[0] to weight)
        }
        return rows.sortedByDescending { it.second }.map { it.first }
    }

    @Volatile private var cached: Pair<String, List<Word>>? = null

    /** 当前的词（按文件修改时间缓存）。读不到就是空表，识别照旧。 */
    fun forFiles(filesDir: File): List<Word> = runCatching {
        val userFile = File(filesDir, USER_FILE)
        val store = com.kingzcheung.xime.settings.CellDictionaryStore(File(filesDir, "cell-dictionaries"))
        val cellFiles = store.read().applied.sorted().map { store.dictionaryFile(it) }.filter { it.isFile }
        val lm = File(filesDir, "rime/t9_ngram.lm")
        val key = (listOf(userFile, lm) + cellFiles).joinToString("|") { "${it.name}:${it.isFile}:${it.length()}:${it.lastModified()}" }
        cached?.let { if (it.first == key) return@runCatching it.second }
        val (manual, user) = if (userFile.isFile) parseUserLines(userFile.readLines(Charsets.UTF_8)) else (emptyList<String>() to emptyList())
        // 细胞词库各自按权重排好后轮流取，一本大词库（如方舟 5000 多条）不会把别的挤掉。
        val perDict = cellFiles.map { f -> f.useLines(Charsets.UTF_8) { cellWords(it) } }
        val cell = sequence {
            val longest = perDict.maxOfOrNull { it.size } ?: 0
            for (i in 0 until longest) for (d in perDict) if (i < d.size) yield(d[i])
        }
        val model = if (lm.isFile) runCatching { WordNgram.open(lm) }.getOrNull() else null
        select(user.asSequence(), cell, model, manual = manual.asSequence()).also { cached = key to it }
    }.getOrDefault(emptyList())
}
