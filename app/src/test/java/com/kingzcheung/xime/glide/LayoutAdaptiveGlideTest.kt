package com.kingzcheung.xime.glide

import com.kingzcheung.xime.keyboard.LetterKeyRect
import com.kingzcheung.xime.settings.DoublePinyinScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.hypot

class LayoutAdaptiveGlideTest {
    private val pyEntries: List<List<String>> by lazy {
        File("src/main/assets/glide_pinyin.txt").readLines()
            .filter { it.isNotBlank() }
            .map { it.trim().split(' ') }
    }
    private val pyLexicon: List<String> by lazy { pinyinCodes(pyEntries, null) }
    private val pySyllables: List<String> by lazy { glideSyllables(pyEntries, null) }
    private val flypyLexicon: List<String> by lazy { pinyinCodes(pyEntries, DoublePinyinScheme.FLYPY) }
    private val flypySyllables: List<String> by lazy { glideSyllables(pyEntries, DoublePinyinScheme.FLYPY) }
    private val enLexicon: List<String> by lazy {
        File("src/main/assets/english.txt").readLines()
            .map { it.trim() }
            .filter { it.length >= 2 && it.all { c -> c in 'a'..'z' } }
            .take(20_000)
    }

    private fun build26Keys(
        keyW: Float = 100f,
        keyH: Float = 140f,
        gapX: Float = 8f,
        gapY: Float = 10f,
        insets: FloatArray = floatArrayOf(0f, 0.5f, 1.5f),
        splitGap: Float = 0f,
        rows: List<String> = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"),
    ): List<GlidePhysicalKey> {
        val out = ArrayList<GlidePhysicalKey>()
        val pitchX = keyW + gapX
        val pitchY = keyH + gapY
        rows.forEachIndexed { r, row ->
            val leftCount = row.length / 2
            row.forEachIndexed { c, ch ->
                val extra = if (splitGap > 0f && c >= leftCount) splitGap else 0f
                val x = (insets[r.coerceAtMost(insets.lastIndex)] + c) * pitchX + extra
                val y = r * pitchY
                out += GlidePhysicalKey(ch.toString(), ch.toString(), LetterKeyRect(x, y, keyW, keyH), ch)
            }
        }
        return out
    }

    private fun build14Keys(keyW: Float = 190f, keyH: Float = 140f): List<GlidePhysicalKey> {
        val rows = listOf(
            listOf("qw", "er", "ty", "ui", "op") to 0f,
            listOf("as", "df", "gh", "jk", "l") to 0f,
            listOf("zx", "cv", "bn", "m") to 0.5f,
        )
        val out = ArrayList<GlidePhysicalKey>()
        rows.forEachIndexed { r, (groups, inset) ->
            groups.forEachIndexed { c, g ->
                val tap = if (g.length == 2) g[0].uppercaseChar() else g[0]
                out += GlidePhysicalKey(g, g, LetterKeyRect((inset + c) * (keyW + 10f), r * (keyH + 10f), keyW, keyH), tap)
            }
        }
        return out
    }

    private fun buildT9Keys(keyW: Float = 260f, keyH: Float = 150f): List<GlidePhysicalKey> {
        val map = LinkedHashMap<Char, LetterKeyRect>()
        for (i in 0 until 8) {
            val digit = ('2'.code + i).toChar()
            val col = (i + 1) % 3
            val row = (i + 1) / 3
            map[digit] = LetterKeyRect(col * (keyW + 12f), row * (keyH + 12f), keyW, keyH)
        }
        return LayoutAnalyzer.fromT9Keys(map)
    }

    /** 构造经过一系列物理键中心（含可选偏移、拐角冲过头或停留）的带时间轨迹。 */
    private fun strokeThroughCenters(
        points: List<Pair<Float, Float>>,
        dwellAtStep: Map<Int, Long> = emptyMap(),
        stepMs: Long = 14L,
        subSteps: Int = 8,
    ): Triple<FloatArray, FloatArray, LongArray> {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val ts = ArrayList<Long>()
        var now = 100L
        for (i in 0 until points.size - 1) {
            val (ax, ay) = points[i]
            val (bx, by) = points[i + 1]
            val steps = if (hypot(bx - ax, by - ay) < 2f) 2 else subSteps
            for (s in 0 until steps) {
                val f = s.toFloat() / steps
                xs += ax + (bx - ax) * f
                ys += ay + (by - ay) * f
                ts += now
                now += stepMs
            }
            dwellAtStep[i]?.let { extra ->
                xs += bx
                ys += by
                now += extra
                ts += now
            }
        }
        xs += points.last().first
        ys += points.last().second
        ts += now
        return Triple(xs.toFloatArray(), ys.toFloatArray(), ts.toLongArray())
    }

    private fun centerOf(keys: List<GlidePhysicalKey>, ch: Char): Pair<Float, Float> {
        val k = keys.first { ch in it.codes }
        return (k.rect.x + k.rect.width * 0.5f) to (k.rect.y + k.rect.height * 0.5f)
    }

    @Test
    fun layoutAnalyzerComputesMonotonicEntropyRepeatAndSplitZonesWithCaching() {
        LayoutAnalyzer.clearCachesForTest()
        val p26 = LayoutAnalyzer.analyze(build26Keys(), "zh_full", pyLexicon)!!
        val p14 = LayoutAnalyzer.analyze(build14Keys(), "zh_full", pyLexicon)!!
        val p9 = LayoutAnalyzer.analyze(buildT9Keys(), "t9_py", pyLexicon)!!

        // H(L)：26 键 = 0，14 键居中（单字母键 l/m 熵为 0，双字母键 > 0），九键最高
        assertEquals(0f, p26.ambiguityEntropyBits, 1e-4f)
        assertTrue("14 键混合歧义 H=${p14.ambiguityEntropyBits}", p14.ambiguityEntropyBits in 0.65f..1.05f)
        assertTrue(
            "九键高歧义 H=${p9.ambiguityEntropyBits} > 14 键 H=${p14.ambiguityEntropyBits}",
            p9.ambiguityEntropyBits > 1.20f && p9.ambiguityEntropyBits > p14.ambiguityEntropyBits + 0.40f,
        )
        assertTrue(p14.isHybridAmbiguity)
        assertEquals(0f, p14.keys.first { it.id == "l" }.keyEntropyBits, 1e-5f)
        assertTrue(p14.keys.first { it.id == "ui" }.keyEntropyBits > 0.8f)

        // R(L) 与轨迹冲突率均严格随合并程度单调上升
        assertTrue("R(26) < R(14) < R(9): ${p26.sameKeyRepeatProb}, ${p14.sameKeyRepeatProb}, ${p9.sameKeyRepeatProb}",
            p26.sameKeyRepeatProb < p14.sameKeyRepeatProb && p14.sameKeyRepeatProb < p9.sameKeyRepeatProb)
        assertTrue("Collision(26) < Collision(14) < Collision(9)",
            p26.trajectoryCollisionRate < p14.trajectoryCollisionRate && p14.trajectoryCollisionRate < p9.trajectoryCollisionRate)

        // 动态基线权重：26 键几何占优，九键语言模型与同键重复占优
        assertTrue(p26.baseWeights.geometricShape > p14.baseWeights.geometricShape)
        assertTrue(p14.baseWeights.geometricShape > p9.baseWeights.geometricShape)
        assertTrue(p9.baseWeights.languageAndContext > p26.baseWeights.languageAndContext)
        assertTrue(p9.baseWeights.sameKeyRepeat > p26.baseWeights.sameKeyRepeat)

        // 缓存复用：相同键位与方案直接命中同一实例
        val p26Cached = LayoutAnalyzer.analyze(build26Keys(), "zh_full", pyLexicon)!!
        assertSame(p26, p26Cached)

        // 分体键盘隔离带检测：不污染局部列距，中缝空白区不误判为按键
        val split = LayoutAnalyzer.analyze(build26Keys(splitGap = 320f), "zh_full", pyLexicon)!!
        assertTrue(split.hasSplitGap && split.splitGapWidth >= 300f)
        assertEquals(p26.colPitch, split.colPitch, 2f)
        val gapMidX = (split.splitGapLeft + split.splitGapRight) * 0.5f
        assertEquals(-1, split.nearestKeyAt(gapMidX, 70f))
    }

    @Test
    fun targetKeyProbabilitySuppressesHighSpeedPassThroughAndDecodesHao() {
        val keys = build26Keys()
        val profile = LayoutAnalyzer.analyze(keys, "zh_full", pyLexicon)!!
        // 用户滑 hao：H -> (高速穿过 G, F, D, S) -> A(明显转向) -> (擦过 W, 高速穿过 E..I) -> O
        val (xs, ys, ts) = strokeThroughCenters(
            listOf(centerOf(keys, 'h'), centerOf(keys, 'a'), centerOf(keys, 'o')),
            subSteps = 14,
        )
        val traj = GlideKinematics.analyze(profile, xs, ys, ts)

        fun prob(ch: Char) = traj.peakKeyTargetProb[profile.primaryKeyForChar(ch)]
        assertTrue("起点 H 目标概率应高: ${prob('h')}", prob('h') > 0.85f)
        assertTrue("拐点 A 目标概率应高: ${prob('a')}", prob('a') > 0.72f)
        assertTrue("终点 O 目标概率应高: ${prob('o')}", prob('o') > 0.85f)
        for (pass in charArrayOf('g', 'f', 'd')) {
            assertTrue("高速途经键 $pass 目标概率应极低: ${prob(pass)}", prob(pass) < 0.12f)
        }

        val cands = AdaptiveGlideEngine.decode(keys, "zh_full", pyLexicon, xs, ys, ts, syllables = pySyllables)
        assertEquals("hao", cands.first().word)
    }

    @Test
    fun nineKeyDecodesSameKeyRepeatsWithoutPauseAndUsesDwellAsBonus() {
        val t9Keys = buildT9Keys()
        val sylCounts = IntArray(pyLexicon.size) { idx ->
            val code = pyLexicon[idx]
            if (code in pySyllables) 1 else 2
        }
        // nihao: 6 -> 4 -> 4 -> 2 -> 6，实际轨迹仅有 6 -> 4 -> 2 -> 6，且无任何刻意停顿！
        val (xs, ys, ts) = strokeThroughCenters(
            listOf(centerOf(t9Keys, 'n'), centerOf(t9Keys, 'i'), centerOf(t9Keys, 'a'), centerOf(t9Keys, 'o')),
            stepMs = 12L,
        )
        val decoded = AdaptiveGlideEngine.decode(
            physicalKeys = t9Keys,
            schemeId = "t9_py",
            lexicon = pyLexicon,
            xs = xs,
            ys = ys,
            ts = ts,
            syllables = pySyllables,
            singleSyllableRankFactor = T9Glide.SINGLE_SYLLABLE_RANK_FACTOR,
            syllableCountByEntry = sylCounts,
        )
        assertTrue("九键无停顿 6->4->2->6 应解出 nihao: ${decoded.map { it.word }}",
            decoded.take(2).any { it.word == "nihao" })
        assertEquals("64426", T9Glide.digits(decoded.first { it.word == "nihao" }.word))

        // 短轨迹 7 -> 4：同时保留 shi (744) 与 si/qi/ri (74) 等同轨歧义候选
        val (sxs, sys, sts) = strokeThroughCenters(
            listOf(centerOf(t9Keys, 's'), centerOf(t9Keys, 'i')),
            stepMs = 12L,
        )
        val shortCands = AdaptiveGlideEngine.decode(
            physicalKeys = t9Keys,
            schemeId = "t9_py",
            lexicon = pyLexicon,
            xs = sxs,
            ys = sys,
            ts = sts,
            syllables = pySyllables,
            limit = 8,
        )
        val words = shortCands.map { it.word }
        assertTrue("九键 7->4 应同时保留同键连按 shi 与单按候选: $words", "shi" in words && words.any { it.length == 2 })
    }

    @Test
    fun fourteenKeyHybridDecodingSupportsFullPinyinDoublePinyinAndIntraKeyPairs() {
        val k14 = build14Keys()
        // 14 键全拼：nihao (bn -> ui -> gh -> as -> op) 与 shui (as -> gh -> ui 同键双字母 u->i)
        for (target in listOf("nihao", "women", "xihuan", "shui")) {
            val pts = target.map { centerOf(k14, it) }
            val (xs, ys, ts) = strokeThroughCenters(pts)
            val cands = AdaptiveGlideEngine.decode(k14, "zh_14", pyLexicon, xs, ys, ts, syllables = pySyllables, limit = 8)
            assertTrue("14 键全拼 $target 应进入前 3: ${cands.map { it.word }}", target in cands.take(3).map { it.word })
        }

        // 14 键小鹤双拼：xihuan -> xihr, women -> womf
        for (target in listOf("xihr", "womf")) {
            val pts = target.map { centerOf(k14, it) }
            val (xs, ys, ts) = strokeThroughCenters(pts)
            val cands = AdaptiveGlideEngine.decode(k14, "zh_14_flypy", flypyLexicon, xs, ys, ts, syllables = flypySyllables, limit = 8)
            assertTrue("14 键双拼 $target 应进入前 3: ${cands.map { it.word }}", target in cands.take(3).map { it.word })
        }
    }

    @Test
    fun unseenCustomLayoutsAdaptAutomaticallyWithoutHardcoding() {
        // 1. 未见过的 Colemak 26 键排列（中英双测）
        val colemak = build26Keys(rows = listOf("qwfpgjluy", "arstdhneio", "zxcvbkm"))
        val (enX, enY, enT) = strokeThroughCenters("hello".map { centerOf(colemak, it) })
        val enCands = AdaptiveGlideEngine.decode(colemak, "en", enLexicon, enX, enY, enT)
        assertEquals("hello", enCands.first().word)

        // 2. 未见过的自建 16 键乱序合并布局（单字母键与双字母键交错）
        val custom16Groups = listOf(
            listOf("qz", "we", "rt", "y", "ui", "op"),
            listOf("a", "sd", "fg", "hj", "kl"),
            listOf("xc", "v", "bn", "m"),
        )
        val custom16 = ArrayList<GlidePhysicalKey>()
        custom16Groups.forEachIndexed { r, row ->
            row.forEachIndexed { c, g ->
                val w = if (g.length == 2) 180f else 110f
                custom16 += GlidePhysicalKey(g, g, LetterKeyRect(c * 175f, r * 140f, w, 130f), g[0])
            }
        }
        val (zhX, zhY, zhT) = strokeThroughCenters("nihao".map { centerOf(custom16, it) })
        val zhCands = AdaptiveGlideEngine.decode(custom16, "zh_custom16", pyLexicon, zhX, zhY, zhT, syllables = pySyllables)
        assertTrue("未见过的自建 16 键合并布局应解出 nihao: ${zhCands.map { it.word }}",
            "nihao" in zhCands.take(3).map { it.word })
    }

    @Test
    fun neverSilentlyDropsValidStrokeAndProtectsPreviousEnglishWordOnLowConfidence() {
        val keys = build26Keys()
        // 构造一条严重偏离键位但长度充足（> 3 键宽）的随意滑行轨迹
        val (xs, ys, ts) = strokeThroughCenters(
            listOf(40f to -65f, 520f to 390f, 880f to -40f),
        )
        val cands = AdaptiveGlideEngine.decode(keys, "en", enLexicon, xs, ys, ts)
        assertFalse("有效长度的滑行不得被静默整串丢弃", cands.isEmpty())

        // 低置信度英文候选不得强行回改上一笔已经上屏的词
        val lowConfCands = listOf(
            GlideCandidate("done", cost = 1.4f, shape = 1.4f, listed = true, confidence = 0.22f),
            GlideCandidate("fine", cost = 1.45f, shape = 1.45f, listed = true, confidence = 0.18f),
        )
        val contractions = EnglishContractions(File("src/main/assets/english_contractions.txt").readLines().asSequence())
        val extra = glideExtraWords(File("src/main/assets/english_glide_words.txt").readLines().asSequence())
        val vocab = contractions.vocabulary(File("src/main/assets/english.txt").readLines(), extra)
        val lm = File("src/main/assets/english_bigrams.txt").bufferedReader().useLines { EnglishBigrams(vocab, it) }
        val prevAmbiguous = PreviousGlide(
            "in",
            listOf(GlideCandidate("in", 0.20f, 0.15f), GlideCandidate("im", 0.22f, 0.16f)),
        ) { it }

        val safePlan = planGlideCommit(lowConfCands, { it }, prevAmbiguous, null, lm, contractions)
        assertNull("极低置信度兜底轨迹不得篡改前一个已上屏词", safePlan.replacePrevious)
        assertTrue("低置信度时保留备选供一键修正", safePlan.alternatives.isNotEmpty())
    }
}
