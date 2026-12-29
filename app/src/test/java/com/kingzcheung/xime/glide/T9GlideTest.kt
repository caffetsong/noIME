package com.kingzcheung.xime.glide

import com.kingzcheung.xime.keyboard.LetterKeyRect
import com.kingzcheung.xime.settings.DoublePinyinScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * 九键滑行（别的用户 11-03：路过的每个键都被算进去，正确率低）：按词表比对整条线，
 * 9 划到 4 是 94，不再带上路过的 8 或 5；同一个键连着两次（你好 64426）也能划出来。
 */
class T9GlideTest {
    private val w = 120f
    private val h = 90f
    private val keys: Map<Char, LetterKeyRect> = buildMap {
        for (digit in 2..9) {
            val index = digit - 1
            put('0' + digit, LetterKeyRect(index % 3 * (w + 6f), index / 3 * (h + 6f), w, h))
        }
    }
    private val entries = File("src/main/assets/glide_pinyin.txt").readLines().filter { it.isNotBlank() }.map { it.trim().split(' ') }
    private val decoder = GlideDecoder(T9Glide.keyboard(keys), T9Glide.codes(entries), GlideScoringProfile.T9.maxEndpoint,
        profile = GlideScoringProfile.T9)

    private fun center(digit: Char) = keys.getValue(digit).let { (it.x + it.width / 2) to (it.y + it.height / 2) }
    private fun collapse(code: String) = buildString { for (c in code) if (isEmpty() || last() != c) append(c) }

    /** 经过各键（拐弯处离键中心最多 [noise] 个键）的折线，线上带一点抖动。 */
    private fun trace(digits: String, random: Random, noise: Float = 0.3f): Pair<FloatArray, FloatArray> {
        val points = collapse(digits).map { digit -> center(digit).let { (x, y) ->
            x + (random.nextFloat() - .5f) * 2 * noise * w to y + (random.nextFloat() - .5f) * 2 * noise * h } }
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        points.zipWithNext().forEach { (a, b) ->
            for (step in 0 until 16) {
                val t = step / 16f
                xs += a.first + (b.first - a.first) * t + (random.nextFloat() - .5f) * 6f
                ys += a.second + (b.second - a.second) * t + (random.nextFloat() - .5f) * 6f
            }
        }
        xs += points.last().first; ys += points.last().second
        return xs.toFloatArray() to ys.toFloatArray()
    }

    @Test fun lettersMapToNineKeyDigits() {
        assertEquals("64426", T9Glide.digits("nihao"))
        assertEquals("94", T9Glide.digits("xi"))
        val flypy = DoublePinyinScheme.BUILTINS.first { it.id == "double_pinyin_flypy" }
        // 小鹤双拼 zhong guo = vs go → 87 46
        assertEquals("8746", T9Glide.codes(listOf(listOf("zhong", "guo")), flypy).single())
    }

    @Test fun aStraightLineThatCrossesOtherKeysTypesOnlyItsEnds() {
        val (xs, ys) = trace("94", Random(1), noise = 0f)
        assertEquals("94", decoder.decode(xs, ys, limit = 1).single().word)
        assertEquals("94", T9Glide.turnDigits(xs, ys, keys))
    }

    /** 常用词合成轨迹：数字串完全对上的比例（旧做法“路过就算”在同样的轨迹上只有约三成）。 */
    @Test fun commonWordsDecodeToTheirDigitsWithinTheLatencyBudget() {
        val random = Random(7)
        var total = 0; var right = 0
        val started = System.nanoTime()
        for (entry in entries.take(500)) {
            val target = T9Glide.digits(entry.joinToString("")) ?: continue
            if (collapse(target).length < 2) continue
            val (xs, ys) = trace(target, random)
            total++
            if (decoder.decode(xs, ys, limit = 1).firstOrNull()?.word == target) right++
        }
        val perWordMs = (System.nanoTime() - started) / 1e6 / total
        println("t9 glide: ${decoder.size} templates, $right/$total exact, ${"%.2f".format(perWordMs)} ms/word")
        assertTrue("accuracy $right/$total", right >= total * 0.85)
        assertTrue("too slow: $perWordMs ms", perWordMs < 50.0)
    }

    /**
     * 同一个键连按划不出来：你好 64426 与 年 6426、我们 96636 与 文 936 是同一条线（用户 11-10：九键划词老出单字）。
     * 九键滑行用来划整词，同一条线先出多音节的词。
     */
    @Test fun aWordBeatsTheSingleSyllableOnTheSameLine() {
        for ((word, digits) in listOf("nihao" to "64426", "women" to "96636", "niubi" to "64824")) {
            val (xs, ys) = trace(digits, Random(3), noise = 0f)
            assertEquals(word, digits, decoder.decode(xs, ys, limit = 1).single().word)
        }
    }

    /**
     * 2026-12-09 顶层原则回归：九键按键大、物理容错高，实际划出的路径和拐点必须优先，
     * 不能让词频更高的异线词（如 行动 94643664）反杀真实划出的词（性能 94646364）。
     */
    @Test fun actualTurnPathBeatsHigherFrequencyDifferentPath() {
        val phoneW = 240f
        val phoneH = 120f
        val phoneKeys: Map<Char, LetterKeyRect> = buildMap {
            for (digit in 2..9) {
                val index = digit - 1
                put('0' + digit, LetterKeyRect(index % 3 * (phoneW + 8f), index / 3 * (phoneH + 8f), phoneW, phoneH))
            }
        }
        val phoneDecoder = GlideDecoder(T9Glide.keyboard(phoneKeys), T9Glide.codes(entries),
            GlideScoringProfile.T9.maxEndpoint, profile = GlideScoringProfile.T9)
        fun phoneCenter(digit: Char) = phoneKeys.getValue(digit).let { (it.x + it.width / 2f) to (it.y + it.height / 2f) }

        // 划 性能 94646364，在中间拐角 6 处偏左 0.35 键宽（仍在 6 键内提前拐向 3），仍应识别为 性能 而非 行动。
        val points = "94646364".mapIndexed { idx, ch ->
            val (cx, cy) = phoneCenter(ch)
            if (idx == 4) (cx - 0.35f * phoneW) to cy else cx to cy
        }
        val xs = points.map { it.first }.toFloatArray()
        val ys = points.map { it.second }.toFloatArray()
        assertEquals("94646364", phoneDecoder.decode(xs, ys, limit = 1).single().word)
    }

    /** 三档布局评分配置必须按按键物理大小严格单调分层（九键大键低容错 < 14/合并键中容错 < 26键小键高容错）。 */
    @Test fun layoutScoringProfilesScaleByKeySize() {
        val t9 = GlideScoringProfile.T9
        val merged = GlideScoringProfile.MERGED
        val qwerty = GlideScoringProfile.QWERTY
        assertTrue(t9.priorWeight < merged.priorWeight && merged.priorWeight < qwerty.priorWeight)
        assertTrue(t9.band < merged.band && merged.band < qwerty.band)
        assertTrue(t9.maxEndpoint < merged.maxEndpoint && merged.maxEndpoint < qwerty.maxEndpoint)
        assertTrue(t9.turnPenalty > merged.turnPenalty && merged.turnPenalty > qwerty.turnPenalty)
        assertTrue(t9.diffShapeMaxGap < merged.diffShapeMaxGap && merged.diffShapeMaxGap < qwerty.diffShapeMaxGap)
    }

    /**
     * 2026-12-10 回归：词表外口语短句「这对吗」（94338462，经过 8 键折返）不得因整词表缺失而被硬塞进「真好啊」（94364262），
     * 接入九键 SyllableGlide 与折线连键还原后应准确拼出 94338462（这对吗）。
     */
    @Test fun unlistedSpokenPhraseZheDuiMaDecodesInsteadOfHijackingToZhenHaoA() {
        val phoneW = 240f
        val phoneH = 120f
        val phoneKeys: Map<Char, LetterKeyRect> = buildMap {
            for (digit in 2..9) {
                val index = digit - 1
                put('0' + digit, LetterKeyRect(index % 3 * phoneW, index / 3 * phoneH, phoneW, phoneH))
            }
        }
        val fullDecoder = GlideDecoder(
            T9Glide.keyboard(phoneKeys),
            T9Glide.codes(entries),
            GlideScoringProfile.T9.maxEndpoint,
            syllables = T9Glide.syllables(entries),
            minPath = T9Glide.MIN_PATH,
            profile = GlideScoringProfile.T9,
        )
        val shape = "9438462"
        val pts = shape.map { ch -> phoneKeys.getValue(ch).let { (it.x + it.width / 2f) to (it.y + it.height / 2f) } }
        var xs = FloatArray((pts.size - 1) * 10 + 1)
        var ys = FloatArray((pts.size - 1) * 10 + 1)
        var p = 0
        for (i in 0 until pts.size - 1) {
            for (k in 0 until 10) {
                val f = k / 10f
                xs[p] = pts[i].first + (pts[i + 1].first - pts[i].first) * f
                ys[p] = pts[i].second + (pts[i + 1].second - pts[i].second) * f
                p++
            }
        }
        xs[p] = pts.last().first
        ys[p] = pts.last().second
        repeat(5) {
            val nx = xs.copyOf(); val ny = ys.copyOf()
            for (i in 1 until xs.lastIndex) {
                nx[i] = (xs[i - 1] + xs[i] + xs[i + 1]) / 3f
                ny[i] = (ys[i - 1] + ys[i] + ys[i + 1]) / 3f
            }
            xs = nx; ys = ny
        }
        val first = fullDecoder.decode(xs, ys, limit = 3).first()
        assertEquals("9438462", GlideDecoder.collapseRepeats(first.word))

        val words = File("src/main/assets/glide_pinyin_words.txt").readLines().filter { it.isNotBlank() }.map { it.trim() }
        val logMax = kotlin.math.ln(entries.size + 1.0)
        val byShape = HashMap<String, MutableList<T9Glide.ShapePiece>>()
        entries.forEachIndexed { idx, syls ->
            val d = T9Glide.digits(syls.joinToString("")) ?: return@forEachIndexed
            val list = byShape.getOrPut(GlideDecoder.collapseRepeats(d)) { ArrayList(4) }
            val w = words[idx]
            if (list.size < 4 && list.none { it.word == w }) list += T9Glide.ShapePiece(d, w, kotlin.math.ln(idx + 2.0) / logMax)
        }
        val fakeLm = object : com.kingzcheung.xime.speech.WordLanguageModel {
            override val bosId: Int = 100
            override val eosId: Int = 101
            private val ids = mapOf("这" to 1, "对吗" to 2, "这对" to 3, "一对" to 4, "一堆" to 5, "吗" to 6, "一" to 7, "对" to 8)
            override fun id(text: String): Int = ids[text] ?: -1
            override fun unigram(id: Int): Double = if (id < 0) -14.0 else -8.0
            override fun bigram(history: Int, word: Int): Double = if (word < 0) -14.0 else when (history to word) {
                100 to 3 -> -5.0; 100 to 1 -> -5.0; 100 to 4 -> -6.5; 100 to 5 -> -7.0; else -> -8.0
            }
            override fun trigram(history2: Int, history: Int, word: Int): Double = if (word < 0) -14.0 else when (Triple(history2, history, word)) {
                Triple(100, 3, 6) -> -4.0; Triple(3, 6, 101) -> -1.0
                Triple(100, 1, 2) -> -4.0; Triple(1, 2, 101) -> -1.0
                else -> -8.0
            }
        }
        val resolved = T9Glide.resolveUnlistedShape(GlideDecoder.collapseRepeats(first.word), first.word, byShape, GlideContextScorer(fakeLm, null))
        assertEquals("94338462" to "这对吗", resolved.first())
    }

    /**
     * 2026-12-10 回归：九键滑行输入词表外复合词「辅助码」（fu zhu ma = 3894862）必须忠实保留 3894862，
     * 不得因零位移吞并音节（如「那把」6222）在末尾多出「吧」（38948622/389486222 → 辅助码吧），
     * 也不得因双造连键与共用拐点（3894 + 48662 = 389448662）误篡改为「复习过吗」。
     */
    @Test fun unlistedCompoundFuZhuMaDoesNotInventTrailingBaOrHijackToFuXiGuoMa() {
        val phoneW = 240f
        val phoneH = 120f
        val phoneKeys: Map<Char, LetterKeyRect> = buildMap {
            for (digit in 2..9) {
                val index = digit - 1
                put('0' + digit, LetterKeyRect(index % 3 * phoneW, index / 3 * phoneH, phoneW, phoneH))
            }
        }
        val fullDecoder = GlideDecoder(
            T9Glide.keyboard(phoneKeys),
            T9Glide.codes(entries),
            GlideScoringProfile.T9.maxEndpoint,
            syllables = T9Glide.syllables(entries),
            minPath = T9Glide.MIN_PATH,
            profile = GlideScoringProfile.T9,
        )
        val shape = "3894862"
        val pts = shape.map { ch -> phoneKeys.getValue(ch).let { (it.x + it.width / 2f) to (it.y + it.height / 2f) } }
        val xs = FloatArray((pts.size - 1) * 12 + 1)
        val ys = FloatArray((pts.size - 1) * 12 + 1)
        var p = 0
        for (i in 0 until pts.size - 1) {
            for (k in 0 until 12) {
                val f = k / 12f
                xs[p] = pts[i].first + (pts[i + 1].first - pts[i].first) * f
                ys[p] = pts[i].second + (pts[i + 1].second - pts[i].second) * f
                p++
            }
        }
        xs[p] = pts.last().first
        ys[p] = pts.last().second

        val first = fullDecoder.decode(xs, ys, limit = 3).first()
        assertEquals("3894862", first.word)

        val words = File("src/main/assets/glide_pinyin_words.txt").readLines().filter { it.isNotBlank() }.map { it.trim() }
        val homophones = HashMap<String, MutableList<Pair<Int, String>>>()
        File("src/main/assets/rime/pinyin_simp.dict.yaml").forEachLine { raw ->
            if (raw.length > 3 && raw[1] == '\t') {
                val tab2 = raw.indexOf('\t', 2)
                if (tab2 > 2) {
                    val weight = raw.substring(tab2 + 1).trim().toIntOrNull() ?: 0
                    if (weight >= 500) homophones.getOrPut(raw.substring(2, tab2)) { ArrayList() }.add(weight to raw.substring(0, 1))
                }
            }
        }
        val topHomophones = homophones.mapValues { (_, list) -> list.sortedByDescending { it.first }.map { it.second }.distinct().take(8) }
        val logMax = kotlin.math.ln(entries.size + 1.0)
        val byShape = HashMap<String, MutableList<T9Glide.ShapePiece>>()
        entries.forEachIndexed { idx, syls ->
            val sylDigits = syls.map { T9Glide.digits(it) ?: return@forEachIndexed }
            if (T9Glide.hasPhantomAbsorbedSyllable(sylDigits)) return@forEachIndexed
            val d = sylDigits.joinToString("")
            val sh = GlideDecoder.collapseRepeats(d)
            val list = byShape.getOrPut(sh) { ArrayList(6) }
            val w = words[idx]
            val prior = kotlin.math.ln(idx + 2.0) / logMax
            if (list.count { it.word.length > 1 || it.digits == d } < 4 && list.none { it.word == w }) {
                list += T9Glide.ShapePiece(d, w, prior)
            }
            if (syls.size == 1) {
                topHomophones[syls[0]].orEmpty().forEachIndexed { hIdx, ch ->
                    if (list.size < 12 && list.none { it.word == ch }) {
                        list += T9Glide.ShapePiece(d, ch, (prior + 0.02 * (hIdx + 1)).coerceAtMost(1.0))
                    }
                }
            }
        }
        // Even if a conversational LM gives 「复习 过吗」 slightly stronger end-of-question probability than 「辅助 码」,
        // 3894862 (辅助码, 0 phantom repeats, 0 overlaps) must still win over 389448662 (复习过吗) and 38948622(2) (辅助码吧).
        val adversarialLm = object : com.kingzcheung.xime.speech.WordLanguageModel {
            override val bosId: Int = 100
            override val eosId: Int = 101
            private val ids = mapOf("辅助" to 1, "码" to 2, "吗" to 3, "复习" to 4, "肚子" to 5, "复制" to 6, "过吗" to 7, "过吧" to 8, "吧" to 9)
            override fun id(text: String): Int = ids[text] ?: -1
            override fun unigram(id: Int): Double = if (id < 0) -14.0 else -8.0
            override fun bigram(history: Int, word: Int): Double = if (word < 0) -14.0 else when (history to word) {
                100 to 1 -> -5.2
                100 to 4, 100 to 5, 100 to 6 -> -5.0
                else -> -9.0
            }
            override fun trigram(history2: Int, history: Int, word: Int): Double = if (word < 0) -14.0 else when (Triple(history2, history, word)) {
                Triple(100, 1, 2) -> -4.2; Triple(1, 2, 101) -> -1.5 // <s> 辅助 码 </s> = -10.9
                Triple(100, 1, 3) -> -7.5; Triple(1, 3, 101) -> -2.0 // <s> 辅助 吗 </s> = -14.7
                Triple(100, 4, 7) -> -3.8; Triple(4, 7, 101) -> -1.2 // <s> 复习 过吗 </s> = -10.0 (stronger raw LM, but +2 repeats +1 overlap!)
                Triple(100, 5, 7) -> -4.5; Triple(5, 7, 101) -> -1.2
                Triple(100, 6, 7) -> -3.9; Triple(6, 7, 101) -> -1.2
                else -> -9.0
            }
        }
        val resolvedWithLm = T9Glide.resolveUnlistedShape(shape, first.word, byShape, GlideContextScorer(adversarialLm, null))
        assertEquals("3894862" to "辅助码", resolvedWithLm.first())
        assertTrue(resolvedWithLm.none { it.first == "389486222" })

        val resolvedWithoutLm = T9Glide.resolveUnlistedShape(shape, first.word, byShape, null)
        assertEquals("3894862", resolvedWithoutLm.first().first)
    }
}
