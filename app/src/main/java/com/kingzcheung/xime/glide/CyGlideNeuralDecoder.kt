package com.kingzcheung.xime.glide

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.kingzcheung.xime.model.ModelStorage
import com.kingzcheung.xime.util.FileLogger
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 26 键 QWERTY 神经滑行解码器（CyGlide v2，INT8 ONNX 3.38 MB）：
 * - 输入 `[1, 96, 6]` 宽高比无关的标准键格坐标与运动学特征，模型内部自带 26 键高斯距离与拐角曲率；
 * - 经由词表前缀树 + 中文可循环音节前缀树 CTC 束搜索解码，原生免疫拐角冲过头/抹角多键与整体偏手，
 *   对单音节、整词与词表外连划均可按大致位置与形状给出最可信候选，不再整串丢弃；
 * - 适用于标准连续 26 键 QWERTY（中文全拼与英文）；双拼、分体/自建非 QWERTY 布局或模型不可用时
 *   自动回退至几何解码器 [GlideDecoder]。
 */
object CyGlideNeuralDecoder {
    private const val TAG = "CyGlideNeuralDecoder"
    const val MODEL_ID = "cyglide-qwerty"
    const val ASSET_PATH = "glide/glide_qwerty_v2.int8.onnx"
    const val MODEL_FILE = "glide_qwerty_v2.int8.onnx"

    internal const val FRAMES = 96
    internal const val FEAT_DIM = 6
    internal const val ALPHA_SIZE = 26
    internal const val NUM_CLASSES = ALPHA_SIZE + 1 // 0 = blank, 1..26 = 'a'..'z'

    private const val LEXICON_BEAM = 24
    private const val SYLLABLE_BEAM = 16
    private const val SYLLABLE_LOOP_COST = 1.0f
    /** 与 CyGlide v2 实测校准一致：先验 = ln(rank + 2)，词表外罚分 15.0 防音节循环多出拐角键。 */
    private const val PRIOR_WEIGHT = 1.0f
    private const val UNLISTED_PRIOR = 15.0f
    private const val NEG_INF = Float.NEGATIVE_INFINITY
    /** 过滤概率低于 ~4.5e-5 的分支，保精度同时保持束搜索 < 0.6 ms。 */
    private const val CHAR_LOGP_CUTOFF = -10.0f

    /** 将神经对数概率差（nat）换算为与几何 [GlideCandidate.cost] 同尺度的代价差。 */
    internal const val NEURAL_NAT_SCALE = 0.045f
    private const val GEO_BONUS_TIGHT = 0.16f
    private const val GEO_BONUS_LOOSE = 0.03f
    private const val GEO_RANK_DECAY = 0.03f
    private const val MAX_NEURAL_SHAPE_KEYS = 28

    private val QWERTY_ROWS = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val ROW_INSETS = floatArrayOf(0f, 0.5f, 1.5f)

    @Volatile private var session: OrtSession? = null
    @Volatile private var inputName: String = "x"
    @Volatile private var loadFailed = false

    private val trieLock = Any()
    private val lexiconTries = HashMap<String, CtcTrie>()
    private var zhSyllableTrie: CtcTrie? = null
    private var zhSyllableByShape: Map<String, String>? = null

    /** 分段仿射映射：把不同设备/横竖屏行缩进（含平板横屏 0/0.252/0.745）精确映射到 CyGlide v2 的标准键格。 */
    internal class QwertyMapper(
        val rowY: FloatArray,
        val rowX0: FloatArray,
        val rowStepX: FloatArray,
        val kh: Float,
    ) {
        fun map(x: Float, y: Float): Pair<Float, Float> {
            val gy = when {
                y <= rowY[1] -> 0.5f + (y - rowY[0]) / (rowY[1] - rowY[0])
                else -> 1.5f + (y - rowY[1]) / (rowY[2] - rowY[1])
            }
            val gx = when {
                gy <= 0.5f -> mapRow(0, x)
                gy >= 2.5f -> mapRow(2, x)
                gy <= 1.5f -> {
                    val t = gy - 0.5f
                    mapRow(0, x) * (1f - t) + mapRow(1, x) * t
                }
                else -> {
                    val t = gy - 1.5f
                    mapRow(1, x) * (1f - t) + mapRow(2, x) * t
                }
            }
            return gx to gy
        }

        private fun mapRow(row: Int, x: Float): Float =
            ROW_INSETS[row] + 0.5f + (x - rowX0[row]) / rowStepX[row]

        companion object {
            /**
             * 判断 [keyboard] 是否为连续标准 26 键 QWERTY 布局并构造映射；
             * 分体键盘（中间有大缝）、自建乱序字母布局返回 null，安全回退到几何解码器。
             */
            fun from(keyboard: GlideKeyboard): QwertyMapper? {
                if (keyboard.centers.size < 26) return null
                val rowY = FloatArray(3)
                val rowX0 = FloatArray(3)
                val rowStepX = FloatArray(3)
                var stepSum = 0f
                for (r in 0 until 3) {
                    val letters = QWERTY_ROWS[r]
                    var ySum = 0f
                    val xs = FloatArray(letters.length)
                    for (i in letters.indices) {
                        val pt = keyboard.centers[letters[i]] ?: return null
                        xs[i] = pt.first
                        ySum += pt.second
                    }
                    // 检查同排按键单调递增且无分体大裂口
                    val diffs = FloatArray(letters.length - 1)
                    for (i in diffs.indices) {
                        val d = xs[i + 1] - xs[i]
                        if (d <= 0f) return null
                        diffs[i] = d
                    }
                    val sorted = diffs.copyOf().apply { sort() }
                    if (sorted.isEmpty()) return null
                    val medianDx = sorted[sorted.size / 2]
                    if (medianDx <= 0f) return null
                    if (sorted[sorted.size - 1] > medianDx * 1.85f) return null
                    // 同一行内各键 Y 偏差不得超过半个键宽（排除非 QWERTY 换行布局）
                    val avgY = ySum / letters.length.coerceAtLeast(1)
                    for (ch in letters) {
                        if (abs(keyboard.centers.getValue(ch).second - avgY) > medianDx * 0.75f) return null
                    }
                    rowY[r] = avgY
                    rowX0[r] = xs[0]
                    rowStepX[r] = (xs[xs.size - 1] - xs[0]) / (letters.length - 1).coerceAtLeast(1)
                    if (rowStepX[r] <= 0f) return null
                    stepSum += rowStepX[r]
                }
                if (rowY[1] <= rowY[0] || rowY[2] <= rowY[1]) return null
                val avgStepX = stepSum / 3f
                val avgRowH = (rowY[2] - rowY[0]) / 2f
                val kh = (avgRowH / avgStepX).coerceIn(0.45f, 2.5f)
                return QwertyMapper(rowY, rowX0, rowStepX, kh)
            }
        }
    }

    /** 紧凑 CSR 前缀树：零 HashMap 装箱，支持词表精确搜索与中文音节循环搜索。 */
    internal class CtcTrie(
        val childStart: IntArray,
        val childChar: ByteArray,
        val childNode: IntArray,
        val wordStart: IntArray,
        val wordText: Array<String>,
        val wordPrior: FloatArray,
    ) {
        fun hasWords(node: Int): Boolean = wordStart[node + 1] > wordStart[node]

        companion object {
            fun build(words: List<String>): CtcTrie {
                val kids = ArrayList<HashMap<Int, Int>>(words.size * 2)
                val terms = ArrayList<ArrayList<Pair<String, Float>>?>(words.size * 2)
                kids += HashMap()
                terms += null

                words.forEachIndexed { rank, word ->
                    if (word.isEmpty() || word.length > GlideDecoder.MAX_WORD) return@forEachIndexed
                    var valid = true
                    for (c in word) if (c !in 'a'..'z') { valid = false; break }
                    if (!valid) return@forEachIndexed
                    val shape = GlideDecoder.collapseRepeats(word)
                    var node = 0
                    for (c in shape) {
                        val ci = c - 'a'
                        var next = kids[node][ci]
                        if (next == null) {
                            next = kids.size
                            kids[node][ci] = next
                            kids += HashMap()
                            terms += null
                        }
                        node = next
                    }
                    val prior = ln(rank + 2.0).toFloat()
                    val list = terms[node] ?: ArrayList<Pair<String, Float>>(2).also { terms[node] = it }
                    if (list.none { it.first == word }) list += word to prior
                }

                val n = kids.size
                val childStart = IntArray(n + 1)
                for (i in 0 until n) childStart[i + 1] = childStart[i] + kids[i].size
                val childChar = ByteArray(childStart[n])
                val childNode = IntArray(childStart[n])
                for (i in 0 until n) {
                    var at = childStart[i]
                    val sortedKeys = kids[i].keys.sorted()
                    for (k in sortedKeys) {
                        childChar[at] = k.toByte()
                        childNode[at] = kids[i].getValue(k)
                        at++
                    }
                }
                val wordStart = IntArray(n + 1)
                for (i in 0 until n) wordStart[i + 1] = wordStart[i] + (terms[i]?.size ?: 0)
                val totalWords = wordStart[n]
                val wordText = Array(totalWords) { "" }
                val wordPrior = FloatArray(totalWords)
                for (i in 0 until n) {
                    var at = wordStart[i]
                    val list = terms[i] ?: continue
                    for ((w, pr) in list) {
                        wordText[at] = w
                        wordPrior[at] = pr
                        at++
                    }
                }
                return CtcTrie(childStart, childChar, childNode, wordStart, wordText, wordPrior)
            }
        }
    }

    data class NeuralCandidate(val word: String, val score: Float, val listed: Boolean)

    fun isReady(): Boolean = session != null

    /** 后台预热 ONNX 会话；失败时不抛出，自动回退几何解码器。 */
    fun ensureLoaded(context: Context): Boolean {
        if (session != null) return true
        if (loadFailed) return false
        synchronized(this) {
            if (session != null) return true
            if (loadFailed) return false
            return try {
                val env = OrtEnvironment.getEnvironment()
                val overrideFile = File(ModelStorage.getModelDir(context, MODEL_ID), MODEL_FILE)
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                    addConfigEntry("session.intra_op.allow_spinning", "0")
                    addConfigEntry("session.inter_op.allow_spinning", "0")
                }
                val ortSession = opts.use { o ->
                    if (overrideFile.isFile) {
                        env.createSession(overrideFile.path, o)
                    } else {
                        val bytes = context.applicationContext.assets.open(ASSET_PATH).use { it.readBytes() }
                        env.createSession(bytes, o)
                    }
                }
                inputName = ortSession.inputNames.firstOrNull() ?: "x"
                session = ortSession
                FileLogger.i(TAG, "CyGlide v2 QWERTY loaded (override=${overrideFile.isFile})")
                true
            } catch (t: Throwable) {
                loadFailed = true
                FileLogger.w(TAG, "CyGlide v2 unavailable, using geometric fallback: ${t.message}")
                false
            }
        }
    }

    /** 与 Python `features_v2` 逐项一致的特征提取：`[FRAMES * FEAT_DIM]` 展平 float 数组。 */
    internal fun extractFeatures(xs: FloatArray, ys: FloatArray, ts: LongArray?, mapper: QwertyMapper): FloatArray {
        val n = xs.size
        val gx = DoubleArray(n)
        val gy = DoubleArray(n)
        val px = DoubleArray(n)
        val py = DoubleArray(n)
        val kh = mapper.kh.toDouble()
        for (i in 0 until n) {
            val (mx, my) = mapper.map(xs[i], ys[i])
            gx[i] = mx.toDouble()
            gy[i] = my.toDouble()
            px[i] = mx.toDouble()
            py[i] = my.toDouble() * kh
        }
        val t = DoubleArray(n)
        if (ts != null && ts.size == n && ts[n - 1] > ts[0]) {
            val t0 = ts[0]
            var prev = 0.0
            for (i in 0 until n) {
                val cur = max(prev, (ts[i] - t0).toDouble())
                t[i] = cur
                prev = cur
            }
        } else {
            for (i in 0 until n) t[i] = i * 10.0
        }

        // 累积物理弧长（去重以对齐 np.unique(s, return_index=True)）
        val sRaw = DoubleArray(n)
        for (i in 1 until n) {
            sRaw[i] = sRaw[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
        }
        val total = sRaw[n - 1]
        val uLen: Int
        val sU = DoubleArray(n)
        val gxU = DoubleArray(n)
        val gyU = DoubleArray(n)
        val pxU = DoubleArray(n)
        val pyU = DoubleArray(n)
        val tU = DoubleArray(n)
        if (total < 1e-6) {
            uLen = n
            for (i in 0 until n) {
                sU[i] = if (n > 1) i.toDouble() / (n - 1) else 0.0
                gxU[i] = gx[i]; gyU[i] = gy[i]; pxU[i] = px[i]; pyU[i] = py[i]; tU[i] = t[i]
            }
        } else {
            var count = 0
            for (i in 0 until n) {
                if (count == 0 || sRaw[i] > sU[count - 1]) {
                    sU[count] = sRaw[i]
                    gxU[count] = gx[i]; gyU[count] = gy[i]
                    pxU[count] = px[i]; pyU[count] = py[i]
                    tU[count] = t[i]
                    count++
                }
            }
            uLen = count
        }

        val gxi = DoubleArray(FRAMES)
        val gyi = DoubleArray(FRAMES)
        val pxi = DoubleArray(FRAMES)
        val pyi = DoubleArray(FRAMES)
        val ti = DoubleArray(FRAMES)
        val sMax = sU[uLen - 1]
        var seg = 1
        for (k in 0 until FRAMES) {
            val q = if (uLen == 1) 0.0 else sMax * k / (FRAMES - 1)
            while (seg < uLen - 1 && sU[seg] < q) seg++
            if (uLen == 1) {
                gxi[k] = gxU[0]; gyi[k] = gyU[0]; pxi[k] = pxU[0]; pyi[k] = pyU[0]; ti[k] = tU[0]
            } else {
                val denom = sU[seg] - sU[seg - 1]
                val f = if (denom <= 0.0) 0.0 else ((q - sU[seg - 1]) / denom).coerceIn(0.0, 1.0)
                gxi[k] = gxU[seg - 1] + f * (gxU[seg] - gxU[seg - 1])
                gyi[k] = gyU[seg - 1] + f * (gyU[seg] - gyU[seg - 1])
                pxi[k] = pxU[seg - 1] + f * (pxU[seg] - pxU[seg - 1])
                pyi[k] = pyU[seg - 1] + f * (pyU[seg] - pyU[seg - 1])
                ti[k] = tU[seg - 1] + f * (tU[seg] - tU[seg - 1])
            }
        }

        val dx = gradient(pxi)
        val dy = gradient(pyi)
        val dt = gradient(ti)
        val tSpan = max(ti[FRAMES - 1] - ti[0], 1.0)
        val spRaw = DoubleArray(FRAMES)
        for (k in 0 until FRAMES) {
            spRaw[k] = hypot(dx[k], dy[k]) / max(dt[k], 1.0) * 10.0
        }
        val out = FloatArray(FRAMES * FEAT_DIM)
        for (k in 0 until FRAMES) {
            var spSum = 0.0
            for (d in -3..3) spSum += spRaw[(k + d).coerceAtLeast(0).coerceAtMost(FRAMES - 1)]
            val sp = (spSum / 7.0).coerceIn(0.0, 5.0)
            val base = k * FEAT_DIM
            out[base] = ((gxi[k] - 5.0) / 3.0).toFloat()
            out[base + 1] = ((gyi[k] - 1.5) / 1.5).toFloat()
            out[base + 2] = (dx[k] * 4.0).toFloat()
            out[base + 3] = (dy[k] * 4.0).toFloat()
            out[base + 4] = ((ti[k] - ti[0]) / tSpan).toFloat()
            out[base + 5] = sp.toFloat()
        }
        return out
    }

    private fun gradient(a: DoubleArray): DoubleArray {
        val n = a.size
        val g = DoubleArray(n)
        if (n < 2) return g
        g[0] = a[1] - a[0]
        g[n - 1] = a[n - 1] - a[n - 2]
        for (i in 1 until n - 1) g[i] = (a[i + 1] - a[i - 1]) * 0.5
        return g
    }

    private fun logSumExp(a: Float, b: Float): Float {
        if (a == NEG_INF) return b
        if (b == NEG_INF) return a
        val m = max(a, b)
        return m + ln(exp((a - m).toDouble()) + exp((b - m).toDouble())).toFloat()
    }

    private class BeamState(
        val key: String,
        var pb: Float,
        var pnb: Float,
        val node: Int,
        val lastChar: Int,
    ) {
        val total: Float get() = logSumExp(pb, pnb)
    }

    /** 前缀树 CTC 束搜索；[loop] 为 true 时在完整音节尾可回根续拼词表外连划。 */
    internal fun beamSearch(
        logProbs: FloatArray,
        trie: CtcTrie,
        width: Int,
        loop: Boolean = false,
        syllCost: Float = SYLLABLE_LOOP_COST,
    ): List<Triple<Float, String, Int>> {
        var beams = ArrayList<BeamState>(width)
        beams.add(BeamState("", 0f, NEG_INF, 0, -1))
        val nextMap = HashMap<String, BeamState>(width * 4)

        fun addState(key: String, pb: Float, pnb: Float, node: Int, lastChar: Int) {
            val prev = nextMap[key]
            if (prev != null) {
                prev.pb = logSumExp(prev.pb, pb)
                prev.pnb = logSumExp(prev.pnb, pnb)
            } else {
                nextMap[key] = BeamState(key, pb, pnb, node, lastChar)
            }
        }

        // 记录根节点每个字母对应的子节点，供 loop 跳转 O(1) 查表。
        val rootChild = IntArray(ALPHA_SIZE) { -1 }
        if (loop) {
            for (at in trie.childStart[0] until trie.childStart[1]) {
                rootChild[trie.childChar[at].toInt()] = trie.childNode[at]
            }
        }

        for (t in 0 until FRAMES) {
            val rowOff = t * NUM_CLASSES
            val blank = logProbs[rowOff]
            nextMap.clear()

            for (bi in 0 until beams.size) {
                val st = beams[bi]
                val tot = st.total
                // 输出空白
                addState(st.key, tot + blank, NEG_INF, st.node, st.lastChar)
                // 延续当前字符（折叠）
                if (st.lastChar >= 0) {
                    val stay = st.pnb + logProbs[rowOff + 1 + st.lastChar]
                    if (stay > NEG_INF) addState(st.key, NEG_INF, stay, st.node, st.lastChar)
                }
                // 沿着前缀树扩展新键
                val node = st.node
                for (at in trie.childStart[node] until trie.childStart[node + 1]) {
                    val ci = trie.childChar[at].toInt()
                    if (ci == st.lastChar) continue
                    val lp = logProbs[rowOff + 1 + ci]
                    if (lp < CHAR_LOGP_CUTOFF) continue
                    val child = trie.childNode[at]
                    val ch = ('a'.code + ci).toChar()
                    val nk = st.key + ch
                    val m = tot + lp
                    addState(nk, NEG_INF, m, child, ci)
                    // 同键跨音节（如 xian+nan → xian|nan）：刚落到该键时分一条跳回根
                    if (loop && trie.hasWords(child) && (nk.length < 2 || nk[nk.length - 2] != '|')) {
                        val rc = rootChild[ci]
                        if (rc >= 0) addState("$nk|$ch", NEG_INF, m - syllCost, rc, ci)
                    }
                }
                // 音节完整时允许跳回根起新音节
                if (loop && node != 0 && trie.hasWords(node)) {
                    for (at in trie.childStart[0] until trie.childStart[1]) {
                        val ci = trie.childChar[at].toInt()
                        if (ci == st.lastChar) continue
                        val lp = logProbs[rowOff + 1 + ci]
                        if (lp < CHAR_LOGP_CUTOFF) continue
                        val child = trie.childNode[at]
                        val ch = ('a'.code + ci).toChar()
                        val nk = "${st.key}|$ch"
                        val m = tot + lp - syllCost
                        addState(nk, NEG_INF, m, child, ci)
                        if (trie.hasWords(child) && (nk.length < 2 || nk[nk.length - 2] != '|')) {
                            val rc = rootChild[ci]
                            if (rc >= 0) addState("$nk|$ch", NEG_INF, m - syllCost, rc, ci)
                        }
                    }
                }
            }

            if (nextMap.size <= width) {
                beams = ArrayList(nextMap.values)
            } else {
                val sorted = nextMap.values.sortedByDescending { it.total }
                beams = ArrayList(width)
                for (i in 0 until width) beams.add(sorted[i])
            }
        }

        val out = ArrayList<Triple<Float, String, Int>>()
        for (st in beams) {
            if (trie.hasWords(st.node)) out += Triple(st.total, st.key, st.node)
        }
        out.sortByDescending { it.first }
        return out
    }

    /** 从 logProbs 解出前 [limit] 个神经候选（无 Android 依赖，供单测直接调用）。 */
    internal fun decodeLogProbs(
        logProbs: FloatArray,
        lexiconTrie: CtcTrie,
        syllableTrie: CtcTrie? = null,
        syllableByShape: Map<String, String>? = null,
        limit: Int = 6,
    ): List<NeuralCandidate> {
        val scores = HashMap<String, Pair<Float, Boolean>>()
        for ((score, _, node) in beamSearch(logProbs, lexiconTrie, LEXICON_BEAM)) {
            for (at in lexiconTrie.wordStart[node] until lexiconTrie.wordStart[node + 1]) {
                val word = lexiconTrie.wordText[at]
                val s = score - PRIOR_WEIGHT * lexiconTrie.wordPrior[at]
                val prev = scores[word]
                if (prev == null || s > prev.first) scores[word] = s to true
            }
        }
        if (syllableTrie != null && syllableByShape != null) {
            val syllResults = beamSearch(logProbs, syllableTrie, SYLLABLE_BEAM, loop = true, syllCost = SYLLABLE_LOOP_COST)
            for (i in 0 until min(3, syllResults.size)) {
                val (score, key, _) = syllResults[i]
                val parts = key.split('|')
                val code = buildString {
                    for (p in parts) append(syllableByShape[p] ?: p)
                }
                if (code.isEmpty() || code.length > GlideDecoder.MAX_SENTENCE_KEYS) continue
                val s = score - PRIOR_WEIGHT * UNLISTED_PRIOR
                val prev = scores[code]
                if (prev == null || s > prev.first) scores[code] = s to (prev?.second ?: false)
            }
        }
        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Pair<Float, Boolean>>> { it.value.first }.thenBy { it.key })
            .take(limit)
            .map { NeuralCandidate(it.key, it.value.first, it.value.second) }
    }

    /**
     * 融合神经候选与几何候选，输出统一尺度的 [GlideCandidate] 列表：
     * - 神经候选保留帧级置信度差（nat → cost），原生压制拐角多键且永不丢单音节；
     * - 几何候选在拟合紧凑（清晰短词）时给予有界加权印证，确保真人清晰短词不退化；
     * - 超长一笔多词句（> 28 键）神经 96 帧分辨率受限，由几何音节搜索主导。
     */
    internal fun fuseCandidates(
        neural: List<NeuralCandidate>,
        geometric: List<GlideCandidate>,
        limit: Int = 6,
    ): List<GlideCandidate> {
        val topNeuralItem = neural.firstOrNull() ?: return geometric.take(limit)
        val geoBest = geometric.firstOrNull() ?: run {
            val topScore = topNeuralItem.score
            return neural.take(limit).map { n ->
                val cost = 0.25f + (topScore - n.score).coerceAtLeast(0f) * NEURAL_NAT_SCALE
                GlideCandidate(n.word, cost, cost, n.listed)
            }
        }
        // 超长连划（一笔多个词）：96 点神经特征按整笔压缩，单键分辨率不足，交给几何音节搜索。
        if (!geoBest.listed && GlideDecoder.collapseRepeats(geoBest.word).length > MAX_NEURAL_SHAPE_KEYS) {
            return geometric.take(limit)
        }

        val topNeural = topNeuralItem.score
        val geoByWord = HashMap<String, Pair<Int, GlideCandidate>>(geometric.size * 2)
        geometric.forEachIndexed { idx, c -> geoByWord[c.word] = idx to c }
        val baseCost = geoBest.cost.coerceIn(0.08f, 0.55f)
        val geoTight = geoBest.shape < 0.35f
        val geoBonusMax = if (geoTight) GEO_BONUS_TIGHT else GEO_BONUS_LOOSE

        val fused = HashMap<String, GlideCandidate>()
        for (n in neural) {
            val natGap = (topNeural - n.score).coerceAtLeast(0f)
            val geoMatch = geoByWord[n.word]
            val bonus = if (geoMatch != null) (geoBonusMax - geoMatch.first * GEO_RANK_DECAY).coerceAtLeast(0.01f) else 0f
            val cost = (baseCost + natGap * NEURAL_NAT_SCALE - bonus).coerceAtLeast(0.01f)
            val shape = geoMatch?.second?.shape ?: cost
            fused[n.word] = GlideCandidate(n.word, cost, shape, n.listed || (geoMatch?.second?.listed == true))
        }
        // 几何独有候选（如极长短语或神经束宽外词）：排在神经高置信候选之后作为备选保留。
        val lastNeural = neural.lastOrNull()
        val neuralFloor = baseCost + (if (neural.size >= 2 && lastNeural != null) (topNeural - lastNeural.score).coerceIn(1.5f, 6.0f) else 3.5f) * NEURAL_NAT_SCALE
        for ((idx, g) in geometric.withIndex()) {
            if (g.word in fused) continue
            val penalty = if (geoTight && idx == 0) 0.09f else 0.16f + idx * 0.04f
            val cost = max(neuralFloor, baseCost + penalty)
            fused[g.word] = g.copy(cost = cost)
        }
        return fused.values
            .sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word })
            .take(limit)
    }

    private fun lexiconTrie(kind: String, words: () -> List<String>): CtcTrie = synchronized(trieLock) {
        lexiconTries.getOrPut(kind) { CtcTrie.build(words()) }
    }

    private fun chineseSyllableData(syllables: () -> List<String>): Pair<CtcTrie, Map<String, String>> = synchronized(trieLock) {
        val existingTrie = zhSyllableTrie
        val existingMap = zhSyllableByShape
        if (existingTrie != null && existingMap != null) return existingTrie to existingMap
        val list = syllables()
        val map = HashMap<String, String>(list.size * 2)
        for (s in list) {
            if (s.all { it in 'a'..'z' }) map.putIfAbsent(GlideDecoder.collapseRepeats(s), s)
        }
        val trie = CtcTrie.build(list)
        zhSyllableTrie = trie
        zhSyllableByShape = map
        trie to map
    }

    /**
     * 对单笔 26 键 QWERTY 轨迹执行神经推理并解码。
     * 不适用（非连续 QWERTY、轨迹过短、模型未就绪）时返回空表，由调用方无缝使用几何结果。
     */
    internal fun decode(
        context: Context,
        keyboard: GlideKeyboard,
        chinese: Boolean,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray?,
        words: () -> List<String>,
        syllables: (() -> List<String>)? = null,
        limit: Int = 6,
    ): List<NeuralCandidate> {
        if (xs.size < 2 || xs.size != ys.size) return emptyList()
        val mapper = QwertyMapper.from(keyboard) ?: return emptyList()
        if (!ensureLoaded(context)) return emptyList()
        val ortSession = session ?: return emptyList()

        // 过短的误触仍按几何 minPath 拒绝，不误抢点按。
        var pathLen = 0f
        for (i in 1 until xs.size) {
            pathLen += hypot((xs[i] - xs[i - 1]) / keyboard.keyUnit, (ys[i] - ys[i - 1]) / keyboard.keyUnit)
        }
        if (pathLen < GlideDecoder.MIN_PATH_KEYS) return emptyList()

        val features = extractFeatures(xs, ys, ts, mapper)
        val logProbs = runInference(ortSession, features) ?: return emptyList()
        val lexTrie = lexiconTrie(if (chinese) "zh" else "en", words)
        val (sTrie, sMap) = if (chinese && syllables != null) chineseSyllableData(syllables) else (null to null)
        return decodeLogProbs(logProbs, lexTrie, sTrie, sMap, limit)
    }

    private fun runInference(ortSession: OrtSession, features: FloatArray): FloatArray? {
        return try {
            val env = OrtEnvironment.getEnvironment()
            val shape = longArrayOf(1L, FRAMES.toLong(), FEAT_DIM.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(features), shape).use { tensor ->
                ortSession.run(mapOf(inputName to tensor)).use { result ->
                    val raw = result[0].value
                    flattenLogProbs(raw)
                }
            }
        } catch (t: Throwable) {
            FileLogger.w(TAG, "CyGlide v2 inference failed: ${t.message}")
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun flattenLogProbs(raw: Any?): FloatArray? {
        val batch = raw as? Array<Array<FloatArray>> ?: return null
        val seq = batch.firstOrNull() ?: return null
        if (seq.size != FRAMES) return null
        val out = FloatArray(FRAMES * NUM_CLASSES)
        for (t in 0 until FRAMES) {
            val row = seq[t]
            if (row.size != NUM_CLASSES) return null
            System.arraycopy(row, 0, out, t * NUM_CLASSES, NUM_CLASSES)
        }
        return out
    }
}
