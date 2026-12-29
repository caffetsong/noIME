package com.kingzcheung.xime.glide

import android.content.Context
import com.kingzcheung.xime.keyboard.LetterKeyRect
import com.kingzcheung.xime.settings.DoublePinyinScheme

/**
 * 滑行词表与模板缓存。
 * - 英文：随包的 english.txt（按词频排序的常用英文词，与英文补全共用）加上缩写的去撇号写法和
 *   english_glide_words.txt 的补充词（english.txt 没有的 fuck、alright 等，只给滑行用）；
 *   连着划时用 english_bigrams.txt 给前后两个词整对打分（[rankGlideChoices]）。
 * - 中文：随包的 glide_pinyin.txt（雾凇词频合并同音后的常用拼音编码，音节用空格隔开，
 *   由 tools/glide_lab/build_pinyin_lexicon.py 生成）。全拼直接连写；双拼按当前方案逐音节换码。
 * 每种词表按布局缓存一份模板。
 */
object GlideLexicon {
    private const val FILE = "english.txt"
    private const val PINYIN_FILE = "glide_pinyin.txt"
    private const val PINYIN_WORDS_FILE = "glide_pinyin_words.txt"
    private var phraseTable: GlidePhrases? = null

    @Synchronized private fun phrases(context: Context): GlidePhrases {
        phraseTable?.let { return it }
        // 扩展表缺失或损坏时，仍可使用原来的词表和音节搜索，不在每次预览时重试。
        val table = try {
            context.assets.open("glide_phrases.bin").use { GlidePhrases.read(it) }
        } catch (_: java.io.IOException) {
            GlidePhrases.EMPTY
        }
        phraseTable = table
        return table
    }

    @Volatile private var pinyinWords: List<String>? = null
    /** 九键编码 → 词表第几项（按 [T9Glide.codes] 的顺序）与同一条线的编码；全拼和各双拼方案各一份。 */
    private val t9Codes = HashMap<Any, T9Codes>()

    private class T9Codes(val index: LinkedHashMap<String, Int>) {
        val lines: Map<String, List<String>> by lazy { T9Glide.lines(index.keys) }
        val shapes: Map<String, List<String>> by lazy { T9Glide.shapes(index.keys) }
    }
    @Volatile private var words: List<String>? = null
    @Volatile private var pinyin: List<List<String>>? = null
    private const val CONTRACTIONS_FILE = "english_contractions.txt"
    private const val BIGRAMS_FILE = "english_bigrams.txt"
    private const val EXTRA_FILE = "english_glide_words.txt"
    @Volatile private var contractions: EnglishContractions? = null
    @Volatile private var bigrams: EnglishBigrams? = null
    /** 英文、全拼、双拼各留一份；双拼换方案（或改了键位）时按方案内容重建。 */
    private val cached = HashMap<String, Pair<Any?, GlideDecoder>>()

    fun words(context: Context): List<String> = words ?: synchronized(this) {
        words ?: vocabulary(context).filter { it.length >= 2 && it.all { char -> char in 'a'..'z' } }.also { words = it }
    }

    /** english.txt 加上插进去的缩写写法（didnt、youre）和滑行补充词（fuck、alright），滑行词表和双词表共用这一个排名。 */
    private fun vocabulary(context: Context): List<String> = contractions(context).vocabulary(
        context.applicationContext.assets.open(FILE).bufferedReader().useLines { it.toList() },
        context.applicationContext.assets.open(EXTRA_FILE).bufferedReader().useLines { glideExtraWords(it) })

    fun contractions(context: Context): EnglishContractions = contractions ?: synchronized(this) {
        contractions ?: context.applicationContext.assets.open(CONTRACTIONS_FILE).bufferedReader()
            .useLines { EnglishContractions(it.toList().asSequence()) }.also { contractions = it }
    }

    /** 英文双词表；须在后台线程调用。 */
    fun bigrams(context: Context): EnglishBigrams = bigrams ?: synchronized(this) {
        bigrams ?: context.applicationContext.assets.open(BIGRAMS_FILE).bufferedReader()
            .useLines { EnglishBigrams(vocabulary(context), it) }.also { bigrams = it }
    }

    /** 已读入的双词表与缩写表；还没读完时为空，这一笔就不按上下文重排、不换缩写。 */
    fun loadedBigrams(): EnglishBigrams? = bigrams
    fun loadedContractions(): EnglishContractions? = contractions

    /** 常用拼音编码，每项是一个词的音节，按常用程度排列。 */
    fun pinyin(context: Context): List<List<String>> = pinyin ?: synchronized(this) {
        pinyin ?: context.applicationContext.assets.open(PINYIN_FILE).bufferedReader().useLines { lines ->
            // 只有四百多个不同音节：共用同一个字符串，三万个词只多几 MB 的列表。
            val syllables = HashMap<String, String>()
            lines.map { it.trim() }.filter { it.isNotEmpty() }
                .map { line -> line.split(' ').map { syllables.getOrPut(it) { it } } }.toList()
        }.also { pinyin = it }
    }

    /** glide_pinyin.txt 每个编码最常用的词，一行对一行（同一脚本生成）。须在后台线程调用。 */
    private fun pinyinWords(context: Context): List<String> = pinyinWords ?: synchronized(this) {
        pinyinWords ?: context.applicationContext.assets.open(PINYIN_WORDS_FILE).bufferedReader()
            .useLines { lines -> lines.map { it.trim() }.toList() }.also { pinyinWords = it }
    }

    /** 布局变化（尺寸、错位、分体）时重建模板；同一布局复用。须在后台线程调用。 */
    fun decoder(context: Context, keyboard: GlideKeyboard): GlideDecoder = cachedDecoder("en", null, keyboard) { words(context) }

    /**
     * 中文滑行：[doublePinyin] 为空时按全拼，否则按该双拼方案的编码。词表里没有的连划另按音节逐键认（#294）。
     * 须在后台线程调用。
     */
    fun chineseDecoder(context: Context, keyboard: GlideKeyboard, doublePinyin: DoublePinyinScheme?): GlideDecoder =
        cachedDecoder(if (doublePinyin == null) "py" else "sp", doublePinyin, keyboard,
            phrases = if (doublePinyin == null) context.applicationContext.let { app -> { phrases(app) } } else null,
            syllables = { glideSyllables(pinyin(context), doublePinyin) }) { pinyinCodes(pinyin(context), doublePinyin) }

    /**
     * 抬手后的整笔识别（兼容既有单字母 [GlideKeyboard] 调用入口）：内部统一转入布局自适应滑行引擎 [decodeStrokePhysical]。
     * 须在后台线程调用。
     */
    fun decodeStroke(context: Context, keyboard: GlideKeyboard, chinese: Boolean, doublePinyin: DoublePinyinScheme?,
        xs: FloatArray, ys: FloatArray, left: String? = null, ts: LongArray? = null,
        options: GlideDecodeOptions = GlideDecodeOptions.FULL): List<GlideCandidate> {
        val halfW = keyboard.keyUnit * 0.5f
        val halfH = keyboard.keyHeight * 0.5f
        val physicalKeys = keyboard.centers.entries.sortedBy { it.key }.map { (ch, center) ->
            val r = keyboard.rects[ch]
            val rect = if (r != null && r.size >= 4) {
                LetterKeyRect(r[0], r[1], (r[2] - r[0]).coerceAtLeast(1f), (r[3] - r[1]).coerceAtLeast(1f))
            } else {
                LetterKeyRect(center.first - halfW, center.second - halfH, keyboard.keyUnit, keyboard.keyHeight)
            }
            GlidePhysicalKey(id = ch.toString(), codes = ch.toString(), rect = rect, tapCode = ch)
        }
        return decodeStrokePhysical(context, physicalKeys, chinese, doublePinyin, xs, ys, left, ts, options, keyboard)
    }

    /**
     * 布局自适应整笔识别：统一支持 26 键、14/17/18 键、乱序十七、分体、平板、蜂窝、ClearFlow 及任意自建布局的中英文全双拼滑行。
     * 须在后台线程调用。
     */
    fun decodeStrokePhysical(
        context: Context,
        physicalKeys: List<GlidePhysicalKey>,
        chinese: Boolean,
        doublePinyin: DoublePinyinScheme?,
        xs: FloatArray,
        ys: FloatArray,
        left: String? = null,
        ts: LongArray? = null,
        options: GlideDecodeOptions = GlideDecodeOptions.FULL,
        precomputedKeyboard: GlideKeyboard? = null,
    ): List<GlideCandidate> = decodeOrEmpty {
        if (physicalKeys.size < 2) return@decodeOrEmpty emptyList()
        val singleLetterKeyboard = precomputedKeyboard ?: if (physicalKeys.all { it.codes.length == 1 } &&
            physicalKeys.map { it.codes[0] }.distinct().size == physicalKeys.size
        ) {
            keyboard(physicalKeys.associate { it.codes[0] to it.rect })
        } else null

        if (!chinese) {
            val lex = words(context)
            val geoCandidates = AdaptiveGlideEngine.decode(
                physicalKeys = physicalKeys,
                schemeId = "en",
                lexicon = lex,
                xs = xs,
                ys = ys,
                ts = ts,
                hasContext = false,
                neuralDecode = null,
                options = options,
                limit = 8,
            )
            if (singleLetterKeyboard == null || !options.enableNeuralExpert) return@decodeOrEmpty geoCandidates
            val neural = CyGlideNeuralDecoder.decode(
                context, singleLetterKeyboard, chinese = false, xs = xs, ys = ys, ts = ts,
                words = { lex }, limit = 6,
            )
            val topNeural = neural.firstOrNull() ?: return@decodeOrEmpty geoCandidates
            val topGeo = geoCandidates.firstOrNull() ?: run {
                val topScore = topNeural.score
                return@decodeOrEmpty neural.take(8).map { n ->
                    val cost = 0.25f + (topScore - n.score).coerceAtLeast(0f) * CyGlideNeuralDecoder.NEURAL_NAT_SCALE
                    GlideCandidate(n.word, cost, cost, n.listed)
                }
            }
            // 英文 26 键保持几何解码首选（真人英文 96.2% 零退化），神经模型仅补充未出现的候选至 Top-2/3。
            val merged = ArrayList<GlideCandidate>(10)
            merged += topGeo
            val seen = HashSet<String>(12).apply { add(topGeo.word) }
            val topNeuralScore = topNeural.score
            for (n in neural.take(3)) {
                if (seen.add(n.word)) {
                    val cost = (topGeo.cost + 0.03f + (topNeuralScore - n.score).coerceAtLeast(0f) * CyGlideNeuralDecoder.NEURAL_NAT_SCALE)
                        .coerceAtLeast(topGeo.cost + 0.01f)
                    merged += GlideCandidate(n.word, cost, cost, n.listed, confidence = (topGeo.confidence - 0.08f).coerceAtLeast(0.15f))
                }
            }
            for (g in geoCandidates.drop(1)) {
                if (seen.add(g.word)) merged += g
            }
            return@decodeOrEmpty merged.take(8)
        }

        val pyEntries = pinyin(context)
        val lex = pinyinCodes(pyEntries, doublePinyin)
        val syls = glideSyllables(pyEntries, doublePinyin)
        val schemeKey = if (doublePinyin == null) "zh_full" else "zh_dp:${doublePinyin.id}"
        val times = ts?.takeIf { it.size == xs.size }
        val candidates = AdaptiveGlideEngine.decode(
            physicalKeys = physicalKeys,
            schemeId = schemeKey,
            lexicon = lex,
            xs = xs,
            ys = ys,
            ts = times,
            syllables = syls,
            phrases = if (doublePinyin == null && singleLetterKeyboard != null) {
                context.applicationContext.let { app -> { phrases(app) } }
            } else null,
            hasContext = !left.isNullOrEmpty(),
            neuralDecode = if (doublePinyin == null && singleLetterKeyboard != null) {
                {
                    CyGlideNeuralDecoder.decode(
                        context, singleLetterKeyboard, chinese = true, xs = xs, ys = ys, ts = times,
                        words = { lex }, syllables = { syls }, limit = 12,
                    )
                }
            } else null,
            options = options,
            limit = 8,
        )
        if (left.isNullOrEmpty() || candidates.size < 2) candidates
        else ChineseGlideContext.model(context.applicationContext.filesDir)?.let { lm ->
            val wordOf = chineseWordOf(context, doublePinyin)
            val maxGap = LayoutAnalyzer.analyze(physicalKeys, schemeKey, lex)?.scoringProfile?.diffShapeMaxGap
                ?: GlideRanking.MAX_GAP
            GlideRanking.rerank(candidates, { code -> listOfNotNull(wordOf(code)) }, GlideContextScorer(lm, left), diffShapeMaxGap = maxGap)
        } ?: candidates
    }

    /** 中文滑行编码（全拼或双拼）→ 它最常用的词；全拼、各双拼方案各一份。两份词表行数对不上时一律查不到。 */
    private val chineseWords = HashMap<Any, Map<String, String>>()

    private fun chineseWordOf(context: Context, doublePinyin: DoublePinyinScheme?): (String) -> String? {
        val map = synchronized(this) {
            val key: Any = doublePinyin ?: "py"
            chineseWords[key] ?: run {
                val entries = pinyin(context); val words = pinyinWords(context)
                val out = HashMap<String, String>()
                if (words.size == entries.size) entries.forEachIndexed { index, syllables ->
                    val code = if (doublePinyin == null) syllables.joinToString("")
                        else syllables.map { doublePinyin.code(it) ?: return@forEachIndexed }.joinToString("")
                    out.putIfAbsent(code, words[index])
                }
                out.also { chineseWords[key] = it }
            }
        }
        return { map[it] }
    }

    /**
     * 整笔认不出时去掉末尾一段再认（11-17 他报「划的时候候选已经对了，一松手字没了」）：快划时抬手那一下手指还在往前甩，
     * 轨迹末端冲出最后一个键一个键宽左右，起止点对不上任何词，整笔就没有候选，什么都不出。
     * 依次去掉末尾 [TAIL_CUTS] 个键宽各认一次，取首选代价最低的那次；去掉后剩下的不到一个键宽就不再试（短划照旧按点按算）。
     * 整笔本来认得出时不走这里，结果不变。
     */
    internal fun decodeTrimmingTail(xs: FloatArray, ys: FloatArray, keyUnit: Float,
        decode: (FloatArray, FloatArray) -> List<GlideCandidate>): List<GlideCandidate> {
        val whole = decode(xs, ys)
        if (whole.isNotEmpty() || xs.size < 3 || xs.size != ys.size || keyUnit <= 0f) return whole
        var length = 0f
        for (i in 1 until xs.size) length += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        var kept = xs.size
        var best = whole
        for (cut in TAIL_CUTS) {
            if (length - cut * keyUnit < keyUnit) break
            val count = keptAfterCut(xs, ys, cut * keyUnit)
            if (count == kept || count < 2) continue
            kept = count
            val trimmed = decode(xs.copyOf(count), ys.copyOf(count))
            val topTrimmed = trimmed.firstOrNull()
            val topBest = best.firstOrNull()
            if (topTrimmed != null && (topBest == null || topTrimmed.cost < topBest.cost)) best = trimmed
        }
        return best
    }

    /**
     * 整笔认不出时先裁尾（抬手甩笔），仍认不出再裁起手小钩（落指滑移）；整笔本来认得出时不走这里。
     */
    internal fun decodeTrimmingEnds(xs: FloatArray, ys: FloatArray, keyUnit: Float,
        decode: (FloatArray, FloatArray) -> List<GlideCandidate>): List<GlideCandidate> {
        val tail = decodeTrimmingTail(xs, ys, keyUnit, decode)
        if (tail.isNotEmpty() || xs.size < 3 || xs.size != ys.size || keyUnit <= 0f) return tail
        var length = 0f
        for (i in 1 until xs.size) length += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        var skipped = 0
        var best = tail
        for (cut in HEAD_CUTS) {
            if (length - cut * keyUnit < keyUnit) break
            val start = startAfterCut(xs, ys, cut * keyUnit)
            if (start == skipped || xs.size - start < 2) continue
            skipped = start
            val trimmed = decode(xs.copyOfRange(start, xs.size), ys.copyOfRange(start, ys.size))
            val topTrimmed = trimmed.firstOrNull()
            val topBest = best.firstOrNull()
            if (topTrimmed != null && (topBest == null || topTrimmed.cost < topBest.cost)) best = trimmed
        }
        return best
    }

    /** 落指时带出的起手钩最多试去掉几个键宽。 */
    internal val HEAD_CUTS = floatArrayOf(0.5f, 1f)

    /** 从开头往后去掉至少 [cut] 长的一段后的起始下标。 */
    private fun startAfterCut(xs: FloatArray, ys: FloatArray, cut: Float): Int {
        var removed = 0f
        var i = 0
        while (i < xs.lastIndex && removed < cut) {
            removed += kotlin.math.hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
            i++
        }
        return i
    }

    /** 抬手前甩出去的那段最多试去掉几个键宽。 */
    internal val TAIL_CUTS = floatArrayOf(0.5f, 1f, 1.5f, 2f, 2.5f)

    /** 从末尾往回去掉至少 [cut] 长的一段后还剩几个点。 */
    private fun keptAfterCut(xs: FloatArray, ys: FloatArray, cut: Float): Int {
        var removed = 0f
        var i = xs.size - 1
        while (i > 0 && removed < cut) {
            removed += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            i--
        }
        return i + 1
    }

    @Volatile private var failureLogged = false

    /** 识别出错（多半是词表读不出来）时返回空；协程取消照常抛出。 */
    internal fun decodeOrEmpty(decode: () -> List<GlideCandidate>): List<GlideCandidate> = try {
        decode()
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!failureLogged) {
            failureLogged = true
            com.kingzcheung.xime.util.FileLogger.w("GlideLexicon", "滑行词表读取或识别失败，这一笔不处理", e)
        }
        emptyList()
    }

    /**
     * 九键滑行出的数字串：全拼、双拼按词表比对整条线最像哪个词的编码（[dictionary] 为真）；
     * 认不出或不是拼音方案时只取起点、拐弯和终点的键。须在后台线程调用。
     */
    fun t9Digits(context: Context, keys: Map<Char, LetterKeyRect>, xs: FloatArray, ys: FloatArray,
        dictionary: Boolean, doublePinyin: DoublePinyinScheme?): String =
        t9Glide(context, keys, xs, ys, dictionary, doublePinyin, alternatives = 0).digits

    /**
     * 九键滑行：[t9Digits] 的数字串，再加同一笔排在其后的 [alternatives] 个编码各自最常用的词（#214）。
     * 九键上只差连按同一个键的词划出来是同一条线（高兴 4269464 和 高中 42694664、晚安 92626 和 早餐 926226），
     * 只能靠词频分先后，而几份词频在这几对上都不可靠。这些词连同形状相近的几个编码一起按前文 [left]（光标前的字）
     * 和上次在这条线上点过的词重排（[GlideRanking]），首选照常打入，其余放进候选栏首选之后，点了直接上屏。
     * [before] 是这一笔之前组合里已有的数字（没有就是空）：重排后同一条线上再按它挑编码（[T9Glide.preferJoint]，
     * 先打 hua 再划 xing 出 滑行 不出 华中），备选给的是整个组合的词（[T9Glide.alternativeChoices]）。
     * 没装词组模型、没有前文、没点过时按形状和词频。词表读不出时没有备选，数字串照常。须在后台线程调用。
     */
    fun t9Glide(context: Context, keys: Map<Char, LetterKeyRect>, xs: FloatArray, ys: FloatArray,
        dictionary: Boolean, doublePinyin: DoublePinyinScheme?, alternatives: Int = T9_ALTERNATIVES,
        before: String = "", left: String? = null, ts: LongArray? = null): T9GlideResult {
        if (dictionary) {
            val decoder = cachedDecoder(if (doublePinyin == null) "t9" else "t9sp", doublePinyin, T9Glide.keyboard(keys),
                GlideScoringProfile.T9.maxEndpoint,
                syllables = { T9Glide.syllables(pinyin(context), doublePinyin) },
                minPath = T9Glide.MIN_PATH,
                profile = GlideScoringProfile.T9) { t9Codes(context, doublePinyin).index.keys.toList() }
            val times = ts?.takeIf { it.size == xs.size }
            val poolSize = maxOf(T9_RANK_POOL, 1 + alternatives.coerceAtLeast(0))
            val geoDecoded = decoder.decode(xs, ys, limit = poolSize, ts = if (doublePinyin == null) times else null)

            // 结合九键多字母概率序列与零位移同键重复解码器（补充拐角擦键抑制与宽松兜底，永不静默丢弃有效九键滑行）
            val t9Physical = LayoutAnalyzer.fromT9Keys(keys, doublePinyin)
            val (t9Lex, t9SylCounts) = t9LetterLexicon(context, doublePinyin)
            val probAdaptive = if (t9Physical.size >= 6) {
                AdaptiveGlideEngine.decode(
                    physicalKeys = t9Physical,
                    schemeId = if (doublePinyin == null) "t9_py" else "t9_dp:${doublePinyin.id}",
                    lexicon = t9Lex,
                    xs = xs,
                    ys = ys,
                    ts = times,
                    syllables = glideSyllables(pinyin(context), doublePinyin),
                    hasContext = !left.isNullOrEmpty() || before.isNotEmpty(),
                    singleSyllableRankFactor = T9Glide.SINGLE_SYLLABLE_RANK_FACTOR,
                    syllableCountByEntry = t9SylCounts,
                    limit = maxOf(6, poolSize * 2),
                ).mapNotNull { cand ->
                    val d = T9Glide.digits(cand.word) ?: return@mapNotNull null
                    cand.copy(word = d)
                }.distinctBy { it.word }
            } else emptyList()

            val decoded = mergeT9Candidates(geoDecoded, probAdaptive, maxOf(poolSize, 4))
            if (decoded.isNotEmpty()) {
                val hasUnlisted = decoded.any { !it.listed }
                val lm = if (!left.isNullOrEmpty() || hasUnlisted) {
                    runCatching { ChineseGlideContext.model(context.applicationContext.filesDir) }.getOrNull()
                } else null
                val fullScorer = lm?.let { GlideContextScorer(it, left) }
                val unlistedResolved = HashMap<String, List<Pair<String, String>>>()
                val expanded = if (!hasUnlisted) decoded else runCatching {
                    val pieces = t9ShapePieces(context, doublePinyin)
                    decoded.map { cand ->
                        if (cand.listed) cand else {
                            val shape = GlideDecoder.collapseRepeats(cand.word)
                            val choices = unlistedResolved.getOrPut(shape) {
                                T9Glide.resolveUnlistedShape(shape, cand.word, pieces, fullScorer)
                            }
                            val bestDigits = choices.firstOrNull()?.first ?: cand.word
                            cand.copy(word = bestDigits)
                        }
                    }.distinctBy { it.word }
                }.getOrElse { decoded }
                val baseWordsOf = t9WordsOf(context, doublePinyin)
                val unlistedTextOf = HashMap<String, String>().apply {
                    unlistedResolved.values.flatten().forEach { (d, w) -> if (w.isNotEmpty()) put(d, w) }
                }
                val wordsOf: (String) -> List<String> = { code ->
                    baseWordsOf(code).ifEmpty { listOfNotNull(unlistedTextOf[code]) }
                }
                val reranked = runCatching {
                    // 同一条线上的词形状一样，不一定都进了前几名：补进来一起比。
                    val firstExpanded = expanded.firstOrNull() ?: return@runCatching expanded
                    val pool = (expanded + expanded.filter { it.listed }.flatMap { decoder.sameShape(it) }).distinctBy { it.word }
                    val line = GlideDecoder.collapseRepeats(firstExpanded.word)
                    val contextScorer = if (!left.isNullOrEmpty()) fullScorer else null
                    GlideRanking.rerank(pool.sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word }),
                        wordsOf, contextScorer, T9GlideMemory.preferred(context.filesDir, line),
                        diffShapeMaxGap = GlideScoringProfile.T9.diffShapeMaxGap)
                }.getOrElse { expanded }.map { it.word }
                // 前面已有组合时，同一条线上挑能和它连成词的编码；连不成照旧。
                val ranked = if (before.isEmpty()) reranked else runCatching {
                    val codes = t9Codes(context, doublePinyin)
                    val entries = pinyin(context)
                    // 词表第几项各音节的数字（双拼按方案换码）；有换不了的音节时为空。
                    val syllableDigits: (Int) -> List<String>? = { index ->
                        entries.getOrNull(index)?.let { syllables ->
                            syllables.map { syllable ->
                                val letters = if (doublePinyin == null) syllable else doublePinyin.code(syllable) ?: return@let null
                                T9Glide.digits(letters) ?: return@let null
                            }
                        }
                    }
                    T9Glide.preferJoint(reranked, before, { codes.shapes[it].orEmpty() }, { codes.index[it] }, syllableDigits)
                }.getOrElse { reranked }
                val primaryCode = ranked.firstOrNull() ?: return T9GlideResult(T9Glide.turnDigits(xs, ys, keys), emptyList())
                val primaryShape = GlideDecoder.collapseRepeats(primaryCode)
                val unlistedSameLineAlts = if (before.isEmpty()) {
                    unlistedResolved[primaryShape].orEmpty().drop(1).mapNotNull { (_, w) -> w.takeIf { it.isNotEmpty() } }
                } else emptyList()
                val words = if (alternatives <= 0) emptyList() else runCatching {
                    val codes = t9Codes(context, doublePinyin)
                    val syllableWords = t9SyllableWords(context, doublePinyin)
                    val wordLookup = t9WordOf(context, doublePinyin)
                    val combinedLookup: (String) -> String? = { code -> wordLookup(code) ?: unlistedTextOf[code] }
                    val baseAlts = T9Glide.alternativesWithSyllable(ranked, before, alternatives, { codes.lines[it].orEmpty() },
                        { codes.shapes[it].orEmpty() }, combinedLookup) { syllableWords[it] }.map { it.second }
                    val firstWord = combinedLookup(before + primaryCode)
                    (unlistedSameLineAlts.filter { it != firstWord } + baseAlts).distinct().take(alternatives + 1)
                }.getOrElse { emptyList() }
                // 左栏读音用的编码（#582）：和打入的划出来是同一条线的那些，按常用程度（含词表外同折线候选如 94338462 / 9438462）。
                val lineCodes = if (alternatives <= 0) emptyList() else runCatching {
                    val unlistedCodes = unlistedResolved[primaryShape].orEmpty().map { it.first }
                    (unlistedCodes + t9Codes(context, doublePinyin).lines[primaryShape].orEmpty()).distinct()
                }.getOrElse { emptyList() }
                return T9GlideResult(primaryCode, words, lineCodes, unlistedTextOf[primaryCode])
            }
        }
        return T9GlideResult(T9Glide.turnDigits(xs, ys, keys), emptyList())
    }

    /** 九键编码 → 这个数字串上的几个词（各拼音最常用的那个，按常用程度，最多 [T9_WORDS_PER_CODE] 个）：行 和 应 都是 9464。 */
    private val t9Words = HashMap<Any, Map<String, List<String>>>()

    private fun t9WordsOf(context: Context, doublePinyin: DoublePinyinScheme?): (String) -> List<String> {
        val map = synchronized(this) {
            val key: Any = doublePinyin ?: "t9"
            t9Words[key] ?: run {
                val entries = pinyin(context); val words = pinyinWords(context)
                val out = HashMap<String, MutableList<String>>()
                if (words.size == entries.size) entries.forEachIndexed { index, syllables ->
                    val letters = if (doublePinyin == null) syllables.joinToString("")
                        else syllables.map { doublePinyin.code(it) ?: return@forEachIndexed }.joinToString("")
                    val code = T9Glide.digits(letters) ?: return@forEachIndexed
                    val list = out.getOrPut(code) { ArrayList(2) }
                    if (list.size < T9_WORDS_PER_CODE) list += words[index]
                }
                out.also { t9Words[key] = it }
            }
        }
        return { map[it].orEmpty() }
    }

    /** 九键编码 → 它最常用的词；两份词表行数对不上（不是同一次生成的）时一律查不到。 */
    private fun t9WordOf(context: Context, doublePinyin: DoublePinyinScheme?): (String) -> String? {
        val index = t9Codes(context, doublePinyin).index
        val words = pinyinWords(context)
        if (words.size != pinyin(context).size) return { null }
        return { code -> index[code]?.let { words.getOrNull(it) } }
    }

    /** 九键编码 → 它最常用的单音节词（一体 和 追 都是 9484，这里给 追）；全拼、各双拼方案各一份。两份词表行数对不上时为空。 */
    private val t9SyllableWords = HashMap<Any, Map<String, String>>()

    private fun t9SyllableWords(context: Context, doublePinyin: DoublePinyinScheme?): Map<String, String> = synchronized(this) {
        val key: Any = doublePinyin ?: "t9"
        t9SyllableWords[key] ?: run {
            val entries = pinyin(context); val words = pinyinWords(context)
            val out = HashMap<String, String>()
            if (words.size == entries.size) entries.forEachIndexed { index, syllables ->
                if (syllables.size != 1) return@forEachIndexed
                val letters = if (doublePinyin == null) syllables[0] else doublePinyin.code(syllables[0]) ?: return@forEachIndexed
                T9Glide.digits(letters)?.let { out.putIfAbsent(it, words[index]) }
            }
            out.also { t9SyllableWords[key] = it }
        }
    }

    private val t9LetterLexicons = HashMap<Any, Pair<List<String>, IntArray>>()

    private fun t9LetterLexicon(context: Context, doublePinyin: DoublePinyinScheme?): Pair<List<String>, IntArray> =
        synchronized(this) {
            val key: Any = doublePinyin ?: "t9_letters"
            t9LetterLexicons[key] ?: run {
                val entries = pinyin(context)
                val words = ArrayList<String>(entries.size)
                val counts = IntArray(entries.size)
                val seen = HashSet<String>(entries.size)
                var outIdx = 0
                for (syllables in entries) {
                    val code = if (doublePinyin == null) syllables.joinToString("")
                    else syllables.map { doublePinyin.code(it) ?: continue }.takeIf { it.size == syllables.size }?.joinToString("") ?: continue
                    if (T9Glide.digits(code) == null || !seen.add(code)) continue
                    words += code
                    counts[outIdx++] = syllables.size
                }
                (words to counts.copyOf(outIdx)).also { t9LetterLexicons[key] = it }
            }
        }

    private fun mergeT9Candidates(
        geo: List<GlideCandidate>,
        adaptive: List<GlideCandidate>,
        limit: Int,
    ): List<GlideCandidate> {
        val topGeoItem = geo.firstOrNull() ?: return adaptive.take(limit)
        val topAdItem = adaptive.firstOrNull() ?: return geo.take(limit)
        val merged = LinkedHashMap<String, GlideCandidate>(geo.size + adaptive.size)
        val adMap = adaptive.associateBy { it.word }
        for ((idx, g) in geo.withIndex()) {
            val ad = adMap[g.word]
            // 两个解码器共同支持该数字编码时给予温和置信加分，保护既有清晰直线/拐点基线同时吸收概率序列纠错。
            val bonus = if (ad != null) 0.025f else 0f
            merged[g.word] = g.copy(
                cost = (g.cost - bonus).coerceAtLeast(0.01f),
                confidence = ad?.confidence ?: g.confidence,
            )
            if (idx == 0 && g.shape > 0.52f && topAdItem.word != g.word && topAdItem.cost + 0.08f < g.cost) {
                merged[topAdItem.word] = topAdItem
            }
        }
        for (ad in adaptive) {
            if (ad.word !in merged) {
                merged[ad.word] = ad.copy(cost = maxOf(ad.cost, (topGeoItem.cost + 0.04f)))
            }
        }
        return merged.values.sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word }).take(limit)
    }

    private fun t9Codes(context: Context, doublePinyin: DoublePinyinScheme?): T9Codes =
        synchronized(this) {
            val key: Any = doublePinyin ?: "t9"
            t9Codes[key] ?: T9Codes(LinkedHashMap<String, Int>().apply {
                for ((code, entry) in T9Glide.codeEntries(pinyin(context), doublePinyin)) put(code, entry)
            }).also { t9Codes[key] = it }
        }

    /** 点了九键滑行的备选 [word]（这一笔打入的是 [digits]）：记下来，下次划同一条线先出它。须在后台线程调用。 */
    fun rememberT9Choice(context: Context, digits: String, word: String) {
        if (digits.isEmpty()) return
        T9GlideMemory.remember(context.filesDir, GlideDecoder.collapseRepeats(digits), word)
    }

    /** 九键滑行在首选之后给几个备选（同一条线上的单音节另可再补一个，见 [T9Glide.alternativesWithSyllable]）。 */
    const val T9_ALTERNATIVES = 2
    /**
     * 九键滑行拿识别结果的前几名（再加同一条线上的词，不用另算形状）按前文、习惯重排。
     * 取 8 名时模拟考卷首选只多 0.5 个点，每笔却多算约 0.9 ms，所以和备选一样取 3 名。
     */
    const val T9_RANK_POOL = 3
    private const val T9_WORDS_PER_CODE = 4
    private const val T9_HOMOPHONES_PER_SYLLABLE = 8
    private const val T9_MAX_SINGLE_PIECES_PER_SHAPE = 12
    private const val SINGLE_CHAR_DICT_FILE = "rime/pinyin_simp.dict.yaml"

    @Volatile private var singleSyllableHomophones: Map<String, List<String>>? = null

    /** 单音节常用同音字表（按词频降序）：glide_pinyin_words 每个读音只留了第一高频单字（如 ma→吗），补齐常用实词单字（码、马、法、栏等）供词表外复合词打分。 */
    private fun syllableHomophones(context: Context): Map<String, List<String>> =
        singleSyllableHomophones ?: synchronized(this) {
            singleSyllableHomophones ?: runCatching {
                val weighted = HashMap<String, ArrayList<Pair<Int, String>>>()
                context.applicationContext.assets.open(SINGLE_CHAR_DICT_FILE).bufferedReader().useLines { lines ->
                    for (raw in lines) {
                        if (raw.length <= 3 || raw[1] != '\t') continue
                        val tab2 = raw.indexOf('\t', 2)
                        if (tab2 <= 2) continue
                        val weight = raw.substring(tab2 + 1).trim().toIntOrNull() ?: continue
                        if (weight < 500) continue
                        val syl = raw.substring(2, tab2)
                        weighted.getOrPut(syl) { ArrayList(8) }.add(weight to raw.substring(0, 1))
                    }
                }
                weighted.mapValues { (_, list) ->
                    list.sortedByDescending { it.first }.map { it.second }.distinct().take(T9_HOMOPHONES_PER_SYLLABLE)
                }
            }.getOrDefault(emptyMap()).also { singleSyllableHomophones = it }
        }

    private val t9ShapePiecesCache = HashMap<Any, Map<String, List<T9Glide.ShapePiece>>>()

    private fun t9ShapePieces(context: Context, doublePinyin: DoublePinyinScheme?): Map<String, List<T9Glide.ShapePiece>> =
        synchronized(this) {
            val key: Any = doublePinyin ?: "t9"
            t9ShapePiecesCache[key] ?: run {
                val entries = pinyin(context); val words = pinyinWords(context)
                val homophones = syllableHomophones(context)
                val logMax = kotlin.math.ln(entries.size + 1.0)
                val out = HashMap<String, MutableList<T9Glide.ShapePiece>>()
                if (words.size == entries.size) entries.forEachIndexed { index, syllables ->
                    val sylDigits = ArrayList<String>(syllables.size)
                    for (syl in syllables) {
                        val letters = if (doublePinyin == null) syl else doublePinyin.code(syl) ?: return@forEachIndexed
                        sylDigits += T9Glide.digits(letters) ?: return@forEachIndexed
                    }
                    if (T9Glide.hasPhantomAbsorbedSyllable(sylDigits)) return@forEachIndexed
                    val code = sylDigits.joinToString("")
                    val shape = GlideDecoder.collapseRepeats(code)
                    val list = out.getOrPut(shape) { ArrayList(6) }
                    val word = words[index]
                    val prior = kotlin.math.ln(index + 2.0) / logMax
                    if (list.count { it.word.length > 1 || it.digits == code } < T9_WORDS_PER_CODE && list.none { it.word == word }) {
                        list += T9Glide.ShapePiece(code, word, prior)
                    }
                    if (syllables.size == 1) {
                        val extraChars = homophones[syllables[0]].orEmpty()
                        for ((hIdx, ch) in extraChars.withIndex()) {
                            if (list.size >= T9_MAX_SINGLE_PIECES_PER_SHAPE) break
                            if (list.none { it.word == ch }) {
                                list += T9Glide.ShapePiece(code, ch, (prior + 0.02 * (hIdx + 1)).coerceAtMost(1.0))
                            }
                        }
                    }
                }
                out.also { t9ShapePiecesCache[key] = it }
            }
        }

    /**
     * 九键滑行实时预览：直接按当前轨迹解出首选数字串并查内存词表（或词表外分段结果）出词，不占 Rime 引擎队列。
     * 已有组合 [before] 时优先查「前组合 + 这一笔」整词，查不到再退回本笔词。须在后台线程调用。
     */
    fun t9PreviewWord(context: Context, keys: Map<Char, LetterKeyRect>, xs: FloatArray, ys: FloatArray,
        dictionary: Boolean, doublePinyin: DoublePinyinScheme?, before: String = "", left: String? = null,
        ts: LongArray? = null): String? {
        if (!dictionary) return null
        val result = t9Glide(context, keys, xs, ys, true, doublePinyin, alternatives = 0, before = before, left = left, ts = ts)
        val digits = result.digits
        if (digits.isEmpty()) return null
        val wordOf = t9WordOf(context, doublePinyin)
        return (if (before.isNotEmpty()) wordOf(before + digits) else null) ?: wordOf(digits) ?: result.unlistedPreview
    }

    private fun cachedDecoder(kind: String, source: Any?, keyboard: GlideKeyboard,
        maxEndpoint: Float = GlideDecoder.MAX_ENDPOINT, syllables: (() -> List<String>)? = null,
        minPath: Float = GlideDecoder.MIN_PATH_KEYS, phrases: (() -> GlidePhrases?)? = null,
        profile: GlideScoringProfile = GlideScoringProfile.QWERTY,
        words: () -> List<String>): GlideDecoder =
        synchronized(this) {
            cached[kind]?.takeIf { (cachedSource, decoder) -> cachedSource == source && decoder.revision == keyboard.revision }?.second
                ?: GlideDecoder(keyboard, words(), maxEndpoint, syllables?.invoke(), minPath, phrases, profile).also { cached[kind] = source to it }
        }

    fun keyboard(keys: Map<Char, LetterKeyRect>): GlideKeyboard {
        val widths = keys.values.map { it.width }.sorted()
        val heights = keys.values.map { it.height }.sorted()
        return GlideKeyboard(widths[widths.size / 2],
            keys.mapValues { (_, rect) -> (rect.x + rect.width / 2f) to (rect.y + rect.height / 2f) },
            keyHeight = heights[heights.size / 2])
    }
}

/**
 * 九键滑行一笔的结果：打入的数字串 [digits]，同一笔其后几个编码最常用的词 [alternatives]（可为空），
 * 和划出来是同一条线的编码 [codes]（左栏读音用，见 [T9Glide.lineReadings]）。
 */
data class T9GlideResult(
    val digits: String,
    val alternatives: List<String>,
    val codes: List<String> = emptyList(),
    val unlistedPreview: String? = null,
)

/** 词的音节连成要划的字母串；同一字母串只留最常用的一次（xi an 与 xian 划法相同，交给 Rime 区分）。 */
internal fun pinyinCodes(entries: List<List<String>>, doublePinyin: DoublePinyinScheme?): List<String> =
    entries.mapNotNull { syllables ->
        if (doublePinyin == null) syllables.joinToString("")
        else syllables.map { doublePinyin.code(it) ?: return@mapNotNull null }.joinToString("")
    }.distinct()

/** 音节逐键识别用的音节编码：词表里单字的读音按常用程度在前，其余标准音节随后；双拼换成方案编码。 */
internal fun glideSyllables(entries: List<List<String>>, doublePinyin: DoublePinyinScheme?): List<String> =
    (entries.asSequence().filter { it.size == 1 }.map { it[0] } + DoublePinyinScheme.SYLLABLES.asSequence())
        .distinct()
        .mapNotNull { syllable -> if (doublePinyin == null) syllable else doublePinyin.code(syllable) }
        .distinct().toList()

/** Use the engine's reading to resolve codes such as xian (xian or xi an). */
internal fun chineseGlideSyllables(
    code: String, doublePinyin: Boolean, readings: List<String>, entries: List<List<String>>,
): List<String>? {
    if (code.isEmpty()) return null
    if (doublePinyin) return code.chunked(2).takeIf { code.length % 2 == 0 }
    val matches = entries.asSequence().filter { syllables ->
        var offset = 0
        syllables.all { syllable ->
            val matches = code.regionMatches(offset, syllable, 0, syllable.length)
            offset += syllable.length
            matches
        } && offset == code.length
    }.distinct().toList()
    for ((readingIndex, reading) in readings.withIndex()) {
        val normalized = java.text.Normalizer.normalize(reading.lowercase(), java.text.Normalizer.Form.NFD)
            .replace("u\u0308", "v").replace(Regex("\\p{M}+"), "").replace(Regex("[1-5]"), "")
        val tokens = normalized.split(Regex("[\\s'’]+"))
        for (start in tokens.indices) {
            val suffix = tokens.drop(start)
            // An unsegmented preedit can be the raw code rather than the chosen reading.
            if (readingIndex > 0 && suffix.size == 1 && matches.size != 1) continue
            if (suffix.joinToString("") == code &&
                (suffix in matches || suffix.all { DoublePinyinScheme.FLYPY.code(it) != null })) return suffix
        }
    }
    return matches.singleOrNull()
}

/** Keep explicit apostrophes with the following syllable so deleting it also removes its separator. */
internal fun chineseCodeSyllables(
    raw: String, doublePinyin: Boolean, readings: List<String>, entries: List<List<String>>,
    allowIncomplete: Boolean = false,
): List<String>? {
    val code = raw.replace("'", "")
    fun mapToRaw(syllables: List<String>): List<String>? {
        var offset = 0
        val result = syllables.map { syllable ->
            val start = offset
            while (offset < raw.length && raw[offset] == '\'') offset++
            if (!raw.regionMatches(offset, syllable, 0, syllable.length)) return null
            offset += syllable.length
            raw.substring(start, offset)
        }.toMutableList()
        if (offset < raw.length && result.isNotEmpty() && raw.drop(offset).all { it == '\'' }) {
            result[result.lastIndex] += raw.substring(offset)
            offset = raw.length
        }
        return result.takeIf { offset == raw.length }
    }
    if (doublePinyin && allowIncomplete && code.isNotEmpty()) {
        // Prefer the engine's actual key boundaries; full-pinyin comments will not match the keys.
        for (reading in readings) {
            val tokens = reading.lowercase().split(Regex("[\\s'’]+"))
            for (start in tokens.indices) {
                val suffix = tokens.drop(start)
                if (suffix.all { it.length in 1..2 && it.all { c -> c in 'a'..'z' || c == ';' } } &&
                    suffix.joinToString("") == code) mapToRaw(suffix)?.let { return it }
            }
        }
        // Explicit separators are boundaries; an unfinished last key remains one deletion.
        val parts = raw.split('\'').filter { it.isNotEmpty() }
        return mapToRaw(parts.flatMap { it.chunked(2) })
    }
    return mapToRaw(chineseGlideSyllables(code, doublePinyin, readings, entries) ?: return null)
}

/**
 * 滑行接管后这一笔什么都没出时记一行日志（11-17「松手字没了」查不到原因：这几处出口以前都不留痕）。
 * 只记原因、点数、轨迹长几个键宽、起点在不在字母键上、有没有实时预览，不记坐标和字。
 */
fun glideDropNote(reason: String, keys: Map<Char, com.kingzcheung.xime.keyboard.LetterKeyRect>, xs: FloatArray, ys: FloatArray, preview: Boolean): String {
    val unit = keys.values.map { minOf(it.width, it.height) }.sorted().let { it.getOrNull(it.size / 2) } ?: 0f
    var length = 0f
    for (i in 1 until minOf(xs.size, ys.size)) length += kotlin.math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    val onLetter = xs.isNotEmpty() && ys.isNotEmpty() &&
        keys.values.any { r -> xs[0] >= r.x && xs[0] < r.x + r.width && ys[0] >= r.y && ys[0] < r.y + r.height }
    val keysLong = if (unit > 0f) "%.1f".format(java.util.Locale.ROOT, length / unit) else "?"
    return "glide dropped reason=$reason points=${xs.size} lengthKeys=$keysLong startOnLetter=$onLetter preview=$preview keys=${keys.size}"
}

fun glideDropNotePhysical(reason: String, keys: List<GlidePhysicalKey>, xs: FloatArray, ys: FloatArray, preview: Boolean): String {
    val map = LinkedHashMap<Char, LetterKeyRect>(keys.size)
    keys.forEachIndexed { idx, k -> map[(0x0100 + idx).toChar()] = k.rect }
    return glideDropNote(reason, map, xs, ys, preview)
}
