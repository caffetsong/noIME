package com.kingzcheung.xime.glide

import com.kingzcheung.xime.keyboard.LetterKeyRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.ln

/**
 * 验证 2026-12-25 滑行识别升级：
 * 1. 起落手甩笔（首尾裁剪）与松弛兜底（单音节/偏手/竖屏宽高比）不再整串丢弃；
 * 2. CyGlide v2 的分段仿射 QWERTY 映射（手机竖屏 + 平板横屏非标准缩进 + 分体/乱序安全回退）；
 * 3. CyGlide v2 特征提取、CTC 前缀树束搜索（含拐角擦过抗多键与词表外音节循环）及双路融合。
 */
class CyGlideAndFallbackTest {
    private fun buildKeys(unit: Float, height: Float, insets: FloatArray = floatArrayOf(0f, 0.5f, 1.5f)): Map<Char, LetterKeyRect> =
        buildMap {
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, letters ->
                letters.forEachIndexed { col, c ->
                    put(c, LetterKeyRect((insets[row] + col) * unit, row * height, unit, height))
                }
            }
        }

    private fun center(keys: Map<Char, LetterKeyRect>, c: Char): Pair<Float, Float> =
        keys.getValue(c).let { (it.x + it.width / 2f) to (it.y + it.height / 2f) }

    private fun lineTrace(keys: Map<Char, LetterKeyRect>, code: String, dx: Float = 0f, dy: Float = 0f): Pair<FloatArray, FloatArray> {
        val pts = code.map { center(keys, it) }
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        pts.zipWithNext().forEach { (a, b) ->
            for (s in 0 until 8) {
                val t = s / 8f
                xs += a.first + (b.first - a.first) * t + dx
                ys += a.second + (b.second - a.second) * t + dy
            }
        }
        xs += pts.last().first + dx
        ys += pts.last().second + dy
        return xs.toFloatArray() to ys.toFloatArray()
    }

    @Test fun sloppyPortraitSingleSyllablesAndWordsAreNeverDropped() {
        // 竖屏手机典型键宽高比（高 = 1.55 × 宽），且整笔明显下偏 + 右偏，超出严格 1.0 键宽门槛
        val unit = 60f
        val height = 93f
        val keys = buildKeys(unit, height)
        val kb = GlideLexicon.keyboard(keys)
        val entries = File("src/main/assets/glide_pinyin.txt").readLines().filter { it.isNotBlank() }.map { it.split(' ') }
        val zhDec = GlideDecoder(kb, pinyinCodes(entries, null), syllables = glideSyllables(entries, null))
        val enWords = File("src/main/assets/english.txt").readLines().map { it.trim() }
            .filter { it.length >= 2 && it.all { c -> c in 'a'..'z' } }
        val enDec = GlideDecoder(kb, enWords)

        for (syl in listOf("ni", "wo", "hao", "shi", "zhe", "xiang")) {
            val (xs, ys) = lineTrace(keys, syl, dx = 0.55f * unit, dy = 0.72f * height)
            val strict = GlideLexicon.decodeTrimmingEnds(xs, ys, kb.keyUnit) { x, y -> zhDec.decode(x, y) }
            val result = if (strict.isNotEmpty()) strict else zhDec.decodeRelaxed(xs, ys)
            assertTrue("单音节 $syl 偏手松弛滑行不应被整串丢弃", result.isNotEmpty())
        }
        for (word in listOf("hello", "world", "about", "think")) {
            val (xs, ys) = lineTrace(keys, word, dx = -0.55f * unit, dy = 0.75f * height)
            val strict = GlideLexicon.decodeTrimmingEnds(xs, ys, kb.keyUnit) { x, y -> enDec.decode(x, y) }
            val result = if (strict.isNotEmpty()) strict else enDec.decodeRelaxed(xs, ys)
            assertTrue("英文 $word 偏手松弛滑行不应被整串丢弃", result.isNotEmpty())
        }
    }

    @Test fun headSlipIsRecoveredByDecodeTrimmingEnds() {
        val unit = 60f
        val height = 80f
        val keys = buildKeys(unit, height)
        val kb = GlideLexicon.keyboard(keys)
        val dec = GlideDecoder(kb, listOf("nihao", "women", "jintian"))
        val (baseX, baseY) = lineTrace(keys, "nihao")
        // 在起手前人为加一段 0.9 键宽的落指滑移钩，严格解码无法匹配
        val hookX = FloatArray(baseX.size + 4)
        val hookY = FloatArray(baseY.size + 4)
        for (k in 0 until 4) {
            val frac = (4 - k) / 4f
            hookX[k] = baseX[0] - 1.25f * unit * frac
            hookY[k] = baseY[0] + 0.35f * unit * frac
        }
        System.arraycopy(baseX, 0, hookX, 4, baseX.size)
        System.arraycopy(baseY, 0, hookY, 4, baseY.size)
        assertTrue(dec.decode(hookX, hookY).isEmpty())
        val recovered = GlideLexicon.decodeTrimmingEnds(hookX, hookY, kb.keyUnit, dec::decode)
        assertEquals("nihao", recovered.firstOrNull()?.word)
    }

    @Test fun qwertyMapperHandlesPhoneAndTabletLandscapeAndRejectsSplitOrCustom() {
        val phoneKeys = buildKeys(60f, 90f, floatArrayOf(0f, 0.5f, 1.5f))
        val phoneMapper = CyGlideNeuralDecoder.QwertyMapper.from(GlideLexicon.keyboard(phoneKeys))
        assertNotNull(phoneMapper)
        for ((row, letters) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex()) {
            val inset = floatArrayOf(0f, 0.5f, 1.5f)[row]
            for ((col, ch) in letters.withIndex()) {
                val (cx, cy) = center(phoneKeys, ch)
                val (gx, gy) = phoneMapper!!.map(cx, cy)
                assertTrue("phone $ch gx=$gx", abs(gx - (inset + col + 0.5f)) < 1e-3f)
                assertTrue("phone $ch gy=$gy", abs(gy - (row + 0.5f)) < 1e-3f)
            }
        }

        // 平板横屏非标准缩进（0 / 0.252 / 0.745）：所有键中心仍应精确映射到标准键格
        val tabKeys = buildKeys(100f, 75f, floatArrayOf(0f, 0.252f, 0.745f))
        val tabMapper = CyGlideNeuralDecoder.QwertyMapper.from(GlideLexicon.keyboard(tabKeys))
        assertNotNull(tabMapper)
        for ((row, letters) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex()) {
            val inset = floatArrayOf(0f, 0.5f, 1.5f)[row]
            for ((col, ch) in letters.withIndex()) {
                val (cx, cy) = center(tabKeys, ch)
                val (gx, gy) = tabMapper!!.map(cx, cy)
                assertTrue("tablet $ch gx=$gx", abs(gx - (inset + col + 0.5f)) < 1e-3f)
                assertTrue("tablet $ch gy=$gy", abs(gy - (row + 0.5f)) < 1e-3f)
            }
        }

        // 分体键盘（中间裂开 2.5 个键宽）：应返回 null 安全回退几何解码器
        val splitKeys = phoneKeys.mapValues { (ch, rect) ->
            if (ch in "yuiophjklnm") rect.copy(x = rect.x + 150f) else rect
        }
        assertNull(CyGlideNeuralDecoder.QwertyMapper.from(GlideLexicon.keyboard(splitKeys)))

        // 自建乱序字母布局（互换 q 与 p）：应返回 null 安全回退几何解码器
        val customKeys = phoneKeys.toMutableMap().apply {
            val q = getValue('q'); val p = getValue('p')
            put('q', p); put('p', q)
        }
        assertNull(CyGlideNeuralDecoder.QwertyMapper.from(GlideLexicon.keyboard(customKeys)))
    }

    @Test fun extractFeaturesProducesFiniteNormalizedSequenceWithAndWithoutTimestamps() {
        val keys = buildKeys(60f, 90f)
        val mapper = CyGlideNeuralDecoder.QwertyMapper.from(GlideLexicon.keyboard(keys))!!
        val (xs, ys) = lineTrace(keys, "nihao")
        val ts = LongArray(xs.size) { it * 12L }
        val fTimed = CyGlideNeuralDecoder.extractFeatures(xs, ys, ts, mapper)
        val fUntimed = CyGlideNeuralDecoder.extractFeatures(xs, ys, null, mapper)
        assertEquals(CyGlideNeuralDecoder.FRAMES * CyGlideNeuralDecoder.FEAT_DIM, fTimed.size)
        assertEquals(fTimed.size, fUntimed.size)
        assertTrue(fTimed.all { it.isFinite() })
        assertTrue(fUntimed.all { it.isFinite() })
        assertEquals(0f, fTimed[4], 1e-4f)
        assertEquals(1f, fTimed[(CyGlideNeuralDecoder.FRAMES - 1) * CyGlideNeuralDecoder.FEAT_DIM + 4], 1e-4f)
    }

    /** 构造合成 CTC 帧对数概率：主序列键高置信峰值，夹杂低置信拐角擦过键，验证前缀树束搜索过滤多键并支持音节循环。 */
    private fun syntheticLogProbs(peaks: List<Pair<Int, Map<Char, Float>>>): FloatArray {
        val lp = FloatArray(CyGlideNeuralDecoder.FRAMES * CyGlideNeuralDecoder.NUM_CLASSES)
        val peakByFrame = peaks.toMap()
        for (t in 0 until CyGlideNeuralDecoder.FRAMES) {
            val dist = FloatArray(CyGlideNeuralDecoder.NUM_CLASSES) { 1e-5f }
            val spec = peakByFrame[t]
            if (spec == null) {
                dist[0] = 0.99f
            } else {
                var sum = 0f
                for ((ch, p) in spec) {
                    val idx = if (ch == '_') 0 else (ch - 'a' + 1)
                    dist[idx] = p
                    sum += p
                }
                if ('_' !in spec) dist[0] = (1f - sum).coerceAtLeast(1e-4f)
            }
            val total = dist.sum()
            val off = t * CyGlideNeuralDecoder.NUM_CLASSES
            for (c in 0 until CyGlideNeuralDecoder.NUM_CLASSES) {
                lp[off + c] = ln((dist[c] / total).toDouble()).toFloat()
            }
        }
        return lp
    }

    @Test fun ctcBeamSearchIgnoresBrushedCornerKeyAndSupportsOovSyllableLoop() {
        val lexTrie = CyGlideNeuralDecoder.CtcTrie.build(listOf("nihao", "nihuao", "ni", "hao", "world", "would"))
        val syllTrie = CyGlideNeuralDecoder.CtcTrie.build(listOf("ni", "hao", "yin", "du", "yi"))
        val syllMap = mapOf("ni" to "ni", "hao" to "hao", "yin" to "yin", "du" to "du", "yi" to "yi")

        // 真实轨迹是 nihao，拐角处轻轻擦过 u（仅 0.25 概率，其余 0.75 为 blank）
        val brushed = syntheticLogProbs(listOf(
            8 to mapOf('n' to 0.95f),
            24 to mapOf('i' to 0.95f),
            36 to mapOf('u' to 0.25f, '_' to 0.75f),
            48 to mapOf('h' to 0.95f),
            68 to mapOf('a' to 0.95f),
            88 to mapOf('o' to 0.95f),
        ))
        val res = CyGlideNeuralDecoder.decodeLogProbs(brushed, lexTrie, syllTrie, syllMap)
        assertEquals("nihao", res.firstOrNull()?.word)

        // 词表外连划 yinduyi：每个目标键持续 3 帧高置信峰，通过音节循环前缀树拼出
        val oov = syntheticLogProbs(listOf(
            6 to mapOf('y' to 0.95f), 7 to mapOf('y' to 0.95f), 8 to mapOf('y' to 0.95f),
            18 to mapOf('i' to 0.95f), 19 to mapOf('i' to 0.95f), 20 to mapOf('i' to 0.95f),
            30 to mapOf('n' to 0.95f), 31 to mapOf('n' to 0.95f), 32 to mapOf('n' to 0.95f),
            44 to mapOf('d' to 0.95f), 45 to mapOf('d' to 0.95f), 46 to mapOf('d' to 0.95f),
            58 to mapOf('u' to 0.95f), 59 to mapOf('u' to 0.95f), 60 to mapOf('u' to 0.95f),
            74 to mapOf('y' to 0.95f), 75 to mapOf('y' to 0.95f), 76 to mapOf('y' to 0.95f),
            88 to mapOf('i' to 0.95f), 89 to mapOf('i' to 0.95f), 90 to mapOf('i' to 0.95f),
        ))
        val oovRes = CyGlideNeuralDecoder.decodeLogProbs(oov, lexTrie, syllTrie, syllMap)
        assertEquals("yinduyi", oovRes.firstOrNull()?.word)
        assertFalse(oovRes.first().listed)
    }

    @Test fun fusionPrefersConfidentNeuralAndNeverDropsWhenGeometricEmpty() {
        val neural = listOf(
            CyGlideNeuralDecoder.NeuralCandidate("nihao", -1.2f, listed = true),
            CyGlideNeuralDecoder.NeuralCandidate("nihuao", -6.5f, listed = true),
        )
        // 几何全空时，神经候选仍直接输出
        val neuralOnly = CyGlideNeuralDecoder.fuseCandidates(neural, emptyList())
        assertEquals("nihao", neuralOnly.firstOrNull()?.word)

        // 几何松散误判为多键长词时，高置信神经仍胜出
        val sloppyGeo = listOf(
            GlideCandidate("nihuao", cost = 0.72f, shape = 0.65f, listed = true),
            GlideCandidate("nihao", cost = 0.85f, shape = 0.78f, listed = true),
        )
        val fused = CyGlideNeuralDecoder.fuseCandidates(neural, sloppyGeo)
        assertEquals("nihao", fused.firstOrNull()?.word)

        // 神经空（双拼或自建布局）时，原样保留几何候选
        assertEquals(sloppyGeo, CyGlideNeuralDecoder.fuseCandidates(emptyList(), sloppyGeo))
    }
}
