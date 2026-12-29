package com.kingzcheung.xime.glide

import com.kingzcheung.xime.keyboard.LetterKeyRect
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 渲染后的单个物理按键输入描述：
 * - [id]：按键在当前布局中的稳定槽位标识（如 "q"、"qw"、"we"、"2"、";"、"g#right"）；
 * - [codes]：该物理按键承载的全部编码字符集合（如 26 键 "a"、14 键 "qw"/"l"、17 键 "we"、九键 "abc"/"pqrs"）；
 * - [rect]：屏幕上实际测量出的键帽边界（根坐标或键盘卡片本地坐标）；
 * - [tapCode]：普通点按该键时送入引擎的代表字符（如 26 键 'a'、14 键 'Q'/'l'、17/18/自建合并键 'w'、九键 '2'）。
 */
data class GlidePhysicalKey(
    val id: String,
    val codes: String,
    val rect: LetterKeyRect,
    val tapCode: Char = codes.firstOrNull() ?: '\u0000',
) {
    val isMultiLetter: Boolean get() = codes.length > 1
}

/** 按键邻接边：包含欧氏距离、按局部键距归一化的各向异性距离及相对方向单位向量。 */
data class KeyNeighborEdge(
    val keyIndex: Int,
    val euclideanDist: Float,
    val anisotropicDist: Float,
    val dirCos: Float,
    val dirSin: Float,
    val angleRad: Float,
)

/** 单个物理按键经 [LayoutAnalyzer] 提取后的完整几何与编码特征。 */
class AnalyzedKey(
    val index: Int,
    val id: String,
    /** 供折线模板唯一定位该物理键的内部单字符标识。 */
    val token: Char,
    val tapCode: Char,
    val codes: CharArray,
    val rect: LetterKeyRect,
    val effectiveTouchRect: LetterKeyRect,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val neighbors: List<KeyNeighborEdge>,
    /** 该按键被词典编码使用的边缘概率 P(k)。 */
    val usageProb: Float,
    /** 已知按下物理键 k 时，各承载字符的条件概率 P(c | k)，与 [codes] 下标一一对应。 */
    val charGivenKeyProbs: FloatArray,
    /** 已知物理键 k 时的字符条件熵 H(C | k)（单位：bit；单字母键恒为 0）。 */
    val keyEntropyBits: Float,
    /** 连续两个编码字符均落在该物理键上的条件转移概率 P(K(c_{i+1}) = k | K(c_i) = k)。 */
    val intraKeyRepeatProb: Float,
) {
    val isMultiLetter: Boolean get() = codes.size > 1

    fun containsPoint(x: Float, y: Float, useEffectiveRegion: Boolean = false): Boolean {
        val r = if (useEffectiveRegion) effectiveTouchRect else rect
        return x >= r.x && x <= r.x + r.width && y >= r.y && y <= r.y + r.height
    }

    /** 点到按键有效触摸核心区的归一化各向异性距离（落在核心区内为 0，擦边逐步增大）。 */
    fun normalizedDistance(x: Float, y: Float, colPitch: Float, rowPitch: Float): Float {
        val coreHalfW = width * 0.28f
        val coreHalfH = height * 0.28f
        val dx = (abs(x - centerX) - coreHalfW).coerceAtLeast(0f) / colPitch.coerceAtLeast(1f)
        val dy = (abs(y - centerY) - coreHalfH).coerceAtLeast(0f) / rowPitch.coerceAtLeast(1f)
        return hypot(dx, dy)
    }

    /** 点到按键中心的归一化各向异性距离。 */
    fun centerAnisotropicDistance(x: Float, y: Float, colPitch: Float, rowPitch: Float): Float {
        val dx = (x - centerX) / colPitch.coerceAtLeast(1f)
        val dy = (y - centerY) / rowPitch.coerceAtLeast(1f)
        return hypot(dx, dy)
    }

    fun probOfChar(c: Char): Float {
        for (i in codes.indices) if (codes[i] == c) return charGivenKeyProbs[i]
        return 0f
    }
}

/** 由布局数学属性（H(L)、R(L)、轨迹冲突密度、键距比）连续推导的解码融合基线权重。 */
data class AdaptiveFusionWeights(
    val geometricShape: Float,
    val keyPosition: Float,
    val kinematicsAndTurn: Float,
    val sameKeyRepeat: Float,
    val languageAndContext: Float,
    val personalization: Float,
) {
    /** 按单条轨迹质量 [quality]（0=极度潦草，1=非常标准）与神经置信度动态调节后的归一化权重。 */
    fun modulateForTrajectory(quality: Float, hasContext: Boolean): AdaptiveFusionWeights {
        val q = quality.coerceIn(0f, 1f)
        // 轨迹标准时提升几何形状与位置权重，潦草时提升运动学拐点锚定与语言模型权重。
        val shapeFactor = 0.65f + 0.65f * q
        val posFactor = 0.72f + 0.50f * q
        val kinFactor = 1.12f - 0.20f * q
        val lmBoost = (1.38f - 0.58f * q) * (if (hasContext) 1.12f else 1.0f)
        val sShape = geometricShape * shapeFactor
        val sPos = keyPosition * posFactor
        val sKin = kinematicsAndTurn * kinFactor
        val sRep = sameKeyRepeat
        val sLm = languageAndContext * lmBoost
        val sPers = personalization
        val total = (sShape + sPos + sKin + sRep + sLm + sPers).coerceAtLeast(1e-5f)
        return AdaptiveFusionWeights(
            geometricShape = sShape / total,
            keyPosition = sPos / total,
            kinematicsAndTurn = sKin / total,
            sameKeyRepeat = sRep / total,
            languageAndContext = sLm / total,
            personalization = sPers / total,
        )
    }
}

/**
 * 布局分析器生成的不可变缓存档案 [LayoutProfile]：
 * 同时服务于 26 键、14 键、17/18 键、乱序十七、九键、分体、蜂窝、ClearFlow 及任意用户自建布局。
 */
class LayoutProfile internal constructor(
    val schemeId: String,
    val geometryFingerprint: Long,
    val fullFingerprint: Long,
    val keys: List<AnalyzedKey>,
    val activeBounds: LetterKeyRect,
    val nonInputZones: List<LetterKeyRect>,
    val hasSplitGap: Boolean,
    val splitGapLeft: Float,
    val splitGapRight: Float,
    val colPitch: Float,
    val rowPitch: Float,
    val medianKeyWidth: Float,
    val medianKeyHeight: Float,
    /** 与 [GlideKeyboard.keyUnit] 兼容的特征尺度单位。 */
    val keyUnit: Float,
    /** 布局字母映射歧义度 H(L) = sum_k P(k) H(C | k)（bit）。单字母布局为 0，14 键约 0.8~0.9，九键约 1.65~1.8。 */
    val ambiguityEntropyBits: Float,
    /** 词典加权同键连续字母概率 R(L) = P(K(c_i) = K(c_{i+1}))。 */
    val sameKeyRepeatProb: Float,
    /** 词典中折叠物理键序列发生多词碰撞的比例（加权概率质量）。 */
    val trajectoryCollisionRate: Float,
    /** 同一折叠物理键轨迹对应的平均词典候选密度。 */
    val meanCandidateDensity: Float,
    /** 折叠轨迹的 90 分位竞争候选数。 */
    val p90CandidateDensity: Float,
    /** 极短轨迹（<=2 个物理键）的平均竞争候选密度。 */
    val shortTrajectoryDensity: Float,
    val baseWeights: AdaptiveFusionWeights,
    private val charToKeys: Array<IntArray>,
    private val collinearMidMask: Array<LongArray>,
) {
    val keyCount: Int get() = keys.size
    val splitGapWidth: Float get() = if (hasSplitGap) (splitGapRight - splitGapLeft).coerceAtLeast(0f) else 0f

    /** 是否存在至少一个承载多字母的合并/多码按键。 */
    val hasMultiLetterKeys: Boolean = keys.any { it.codes.size > 1 }

    /** 是否同时包含单字母键与多字母键（如 14 键、17 键、18 键及混合自建布局）。 */
    val isHybridAmbiguity: Boolean = hasMultiLetterKeys && keys.any { it.codes.size == 1 }

    /** 归一化歧义强度 [0, 1]（0 = 无编码歧义，~0.53 = 14 键双字母混合键，~0.96..1.0 = 九键级高歧义）。 */
    val normalizedAmbiguity: Float = (ambiguityEntropyBits / 1.35f).coerceIn(0f, 1f)

    /** 物理键 token 对应的 [GlideKeyboard]，供几何 DTW 专家直接在物理键中心空间构建模板。 */
    val tokenKeyboard: GlideKeyboard by lazy {
        GlideKeyboard(
            keyUnit = keyUnit,
            centers = keys.associate { it.token to (it.centerX to it.centerY) },
            rects = keys.associate {
                it.token to floatArrayOf(it.rect.x, it.rect.y, it.rect.x + it.rect.width, it.rect.y + it.rect.height)
            },
            keyHeight = rowPitch,
        )
    }

    /** 由该布局物理网格密度与歧义特征连续推导出的 [GlideScoringProfile]（零硬编码布局分支）。 */
    val scoringProfile: GlideScoringProfile by lazy {
        val h = normalizedAmbiguity
        // 物理单键占键盘总宽比例（10 列 ~0.10，5~7 列 ~0.14..0.20，3 列超宽大键 ~0.33）：
        // 仅当物理键宽跨入大网格区（>21% 总宽）时才收紧异线起止点与异线词频权重，保护 5~7 列合并键的自然偏手容错。
        val colSpanRatio = colPitch / activeBounds.width.coerceAtLeast(1f)
        val wideGridFactor = ((colSpanRatio - 0.21f) / 0.12f).coerceIn(0f, 1f)
        val priorW = (0.20f - 0.145f * wideGridFactor - 0.015f * h * (1f - wideGridFactor)).coerceIn(0.05f, 0.20f)
        val band = (8f - 2.2f * wideGridFactor).roundToInt().coerceIn(5, 8)
        val maxEp = (1.0f - 0.22f * wideGridFactor).coerceIn(0.76f, 1.05f)
        val turnPen = (0.05f * wideGridFactor).coerceIn(0f, 0.055f)
        val maxGap = (GlideRanking.MAX_GAP * (1.0 - 0.75 * wideGridFactor - 0.20 * h))
            .coerceAtLeast(2.0).coerceAtMost(max(2.0, GlideRanking.MAX_GAP))
        // 同键重复概率越高，零位移连键的几何惩罚越低（由词频与序列概率消歧）。
        val repCost = ((SyllableGlide.KEY_COST + SyllableGlide.REPEAT_COST) *
            (1f - 0.92f * (sameKeyRepeatProb / 0.26f).coerceIn(0f, 1f))).coerceIn(0.05f, 1.05f)
        GlideScoringProfile(
            priorWeight = priorW,
            band = band,
            maxEndpoint = maxEp,
            turnPenalty = turnPen,
            diffShapeMaxGap = maxGap,
            repeatStepCost = repCost,
        )
    }

    /** 查询承载字符 [c] 的全部物理按键下标（绝大多数字符仅 1 个键；分体双 G 等布局可有 2 个键）。 */
    fun keysForChar(c: Char): IntArray {
        val code = c.code
        return if (code in charToKeys.indices) charToKeys[code] else EMPTY_INT_ARRAY
    }

    /** 查询承载字符 [c] 的主物理按键下标；不存在时返回 -1。 */
    fun primaryKeyForChar(c: Char): Int = keysForChar(c).firstOrNull() ?: -1

    /** 判断编码串 [word] 中的所有字符在当前布局上是否均可输入。 */
    fun canEncode(word: String): Boolean {
        if (word.isEmpty()) return false
        for (i in word.indices) if (keysForChar(word[i]).isEmpty()) return false
        return true
    }

    /**
     * 将字母/编码串映射为物理按键 token 序列；分体重复键（如双 G）自动挑选与上下文相邻键距离最近的物理键。
     */
    fun physicalKeyIndices(word: String): IntArray? {
        if (word.isEmpty()) return null
        val n = word.length
        val out = IntArray(n)
        for (i in 0 until n) {
            val candidates = keysForChar(word[i])
            if (candidates.isEmpty()) return null
            if (candidates.size == 1) {
                out[i] = candidates[0]
            } else {
                // 双物理键（如分体右半 G）：按前驱或后继键的最小距离就近选取。
                val refChar = if (i > 0) word[i - 1] else if (i + 1 < n) word[i + 1] else word[i]
                val refKey = keysForChar(refChar).firstOrNull() ?: candidates[0]
                val rk = keys[refKey]
                var best = candidates[0]
                var bestDist = Float.POSITIVE_INFINITY
                for (cand in candidates) {
                    val ck = keys[cand]
                    val d = hypot(ck.centerX - rk.centerX, ck.centerY - rk.centerY)
                    if (d < bestDist) {
                        bestDist = d
                        best = cand
                    }
                }
                out[i] = best
            }
        }
        return out
    }

    /** 映射为物理键 token 串（保留同键重复）。 */
    fun physicalTokenString(word: String): String? {
        val idx = physicalKeyIndices(word) ?: return null
        val chars = CharArray(idx.size) { keys[idx[it]].token }
        return String(chars)
    }

    /** 映射为折叠同键重复后的物理键轨迹签名 collapse(K(word))。 */
    fun collapsedPhysicalSignature(word: String): String? {
        val idx = physicalKeyIndices(word) ?: return null
        val sb = StringBuilder(idx.size)
        var prev = -1
        for (k in idx) {
            if (k != prev) {
                sb.append(keys[k].token)
                prev = k
            }
        }
        return sb.toString()
    }

    /**
     * 映射为同时折叠同键重复与零偏折共线途经键后的等效几何折线签名（任意布局自适应版 straightLine）：
     * 例如九键 "women" (9-6-6-3-6) 与 "wen" (9-3-6) 均折叠为 "936"，共享同一几何折线词桶以由词频与音节数消歧。
     */
    fun straightPhysicalSignature(word: String): String? {
        val idx = physicalKeyIndices(word) ?: return null
        val list = ArrayList<Int>(idx.size)
        for (k in idx) {
            if (list.lastOrNull() != k) list += k
        }
        var i = 1
        while (i < list.size - 1) {
            if (isCollinearPassThrough(list[i - 1], list[i], list[i + 1])) {
                list.removeAt(i)
                if (i > 1) i--
            } else {
                i++
            }
        }
        val chars = CharArray(list.size) { keys[list[it]].token }
        return String(chars)
    }

    /** 将解码出的精确编码串转换为只认点按代表键码的合并方案输入（仅用于不支持精确小写派生的外部 17/18 键方案）。 */
    fun toRepresentativeTapString(word: String): String {
        val idx = physicalKeyIndices(word) ?: return word
        return String(CharArray(idx.size) { keys[idx[it]].tapCode })
    }

    /** 判断物理键 [mid] 是否近似共线地位于物理键 [from] → [to] 的直线必经路径上。 */
    fun isCollinearPassThrough(from: Int, mid: Int, to: Int): Boolean {
        if (from !in keys.indices || mid !in keys.indices || to !in keys.indices) return false
        if (from == mid || to == mid || from == to || mid >= 64) return false
        return (collinearMidMask[from][to] and (1L shl mid)) != 0L
    }

    /** 判断线段 (x0, y0) -> (x1, y1) 是否跨越了分体键盘的中央空白隔离带。 */
    fun crossesSplitGap(x0: Float, x1: Float): Boolean {
        if (!hasSplitGap) return false
        val lo = min(x0, x1)
        val hi = max(x0, x1)
        return lo < splitGapLeft && hi > splitGapRight
    }

    /**
     * 计算两点在扣除分体中缝空白区后的有效键盘运动距离（避免跨越分体空白产生虚假长路径与速度突变）。
     */
    fun effectiveDistance(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        var dx = abs(x1 - x0)
        if (hasSplitGap) {
            val lo = min(x0, x1)
            val hi = max(x0, x1)
            val overlap = (min(hi, splitGapRight) - max(lo, splitGapLeft)).coerceAtLeast(0f)
            // 保留 0.35 个列距作为跨半区最小过渡尺度，扣掉多余中缝空白。
            val deductible = (overlap - 0.35f * colPitch).coerceAtLeast(0f)
            dx = (dx - deductible).coerceAtLeast(0f)
        }
        return hypot(dx, y1 - y0)
    }

    /** 查找坐标 (x, y) 命中的最佳物理按键下标；落在中缝等非输入空白区过远时返回 -1。 */
    fun nearestKeyAt(x: Float, y: Float, maxNormalizedDist: Float = 1.15f): Int {
        if (hasSplitGap && x > splitGapLeft + 0.25f * colPitch && x < splitGapRight - 0.25f * colPitch) {
            // 位于分体中缝核心空白带内：不归属任何按键。
            return -1
        }
        var best = -1
        var bestDist = maxNormalizedDist
        for (k in keys) {
            if (k.containsPoint(x, y, useEffectiveRegion = false)) {
                val d = k.centerAnisotropicDistance(x, y, colPitch, rowPitch) * 0.5f
                if (d < bestDist) {
                    bestDist = d
                    best = k.index
                }
            } else {
                val d = k.centerAnisotropicDistance(x, y, colPitch, rowPitch)
                if (d < bestDist) {
                    bestDist = d
                    best = k.index
                }
            }
        }
        return best
    }

    companion object {
        private val EMPTY_INT_ARRAY = IntArray(0)
    }
}

/**
 * 渲染级键盘布局分析器：
 * 从真实测量出的物理按键矩形与当前输入方案词典自动计算几何、邻接、编码熵、同键连按率、轨迹冲突密度与融合权重，
 * 并通过线程安全 LRU 缓存复用 [LayoutProfile]。
 */
object LayoutAnalyzer {
    private const val MAX_GEOMETRY_CACHE = 16
    private const val MAX_PROFILE_CACHE = 24
    private val LN2 = ln(2.0)

    private class GeometryExtract(
        val fingerprint: Long,
        val specs: List<GlidePhysicalKey>,
        val tokens: CharArray,
        val effectiveRects: List<LetterKeyRect>,
        val neighbors: List<List<KeyNeighborEdge>>,
        val activeBounds: LetterKeyRect,
        val nonInputZones: List<LetterKeyRect>,
        val hasSplitGap: Boolean,
        val splitGapLeft: Float,
        val splitGapRight: Float,
        val colPitch: Float,
        val rowPitch: Float,
        val medianWidth: Float,
        val medianHeight: Float,
        val keyUnit: Float,
        val collinearMidMask: Array<LongArray>,
    )

    private val geometryCache = object : LinkedHashMap<Long, GeometryExtract>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, GeometryExtract>?): Boolean =
            size > MAX_GEOMETRY_CACHE
    }

    private val profileCache = object : LinkedHashMap<Long, LayoutProfile>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, LayoutProfile>?): Boolean =
            size > MAX_PROFILE_CACHE
    }

    private val T9_LETTERS = mapOf(
        '2' to "abc",
        '3' to "def",
        '4' to "ghi",
        '5' to "jkl",
        '6' to "mno",
        '7' to "pqrs",
        '8' to "tuv",
        '9' to "wxyz",
    )

    /** 由常规单字母键位图（26 键、乱序十七、含分号双拼等）构造物理按键列表。 */
    fun fromSingleLetterKeys(keys: Map<Char, LetterKeyRect>): List<GlidePhysicalKey> =
        keys.entries.sortedBy { it.key }.map { (ch, rect) ->
            GlidePhysicalKey(id = ch.toString(), codes = ch.toString(), rect = rect, tapCode = ch)
        }

    /** 由九键数字键位图（2..9）构造携带多字母集合的物理按键列表。 */
    fun fromT9Keys(
        keys: Map<Char, LetterKeyRect>,
        doublePinyin: com.kingzcheung.xime.settings.DoublePinyinScheme? = null,
    ): List<GlidePhysicalKey> =
        keys.entries.filter { it.key in '2'..'9' }.sortedBy { it.key }.map { (digit, rect) ->
            val letters = T9_LETTERS[digit].orEmpty()
            GlidePhysicalKey(id = digit.toString(), codes = letters, rect = rect, tapCode = digit)
        }

    /**
     * 分析或命中缓存返回 [LayoutProfile]。
     * 必须在后台线程（如 `Dispatchers.Default`）调用词典统计；几何未变且方案未变时 O(|K|) 命中缓存直接返回。
     */
    fun analyze(
        physicalKeys: List<GlidePhysicalKey>,
        schemeId: String,
        lexicon: List<String>,
    ): LayoutProfile? {
        val clean = physicalKeys.filter { k ->
            k.codes.isNotEmpty() &&
                k.rect.x.isFinite() && k.rect.y.isFinite() &&
                k.rect.width.isFinite() && k.rect.height.isFinite() &&
                k.rect.width > 0f && k.rect.height > 0f
        }.sortedWith(compareBy<GlidePhysicalKey>({ it.id }, { it.rect.y }, { it.rect.x }))
        if (clean.size < 2) return null

        val geomFp = computeGeometryFingerprint(clean)
        val fullFp = computeFullFingerprint(geomFp, schemeId, lexicon)
        synchronized(profileCache) {
            profileCache[fullFp]?.let { return it }
        }

        val geom = synchronized(geometryCache) {
            geometryCache[geomFp] ?: extractGeometry(geomFp, clean).also { geometryCache[geomFp] = it }
        }

        val profile = buildFullProfile(geom, schemeId, fullFp, lexicon)
        synchronized(profileCache) {
            profileCache[fullFp] = profile
        }
        return profile
    }

    /** 快速计算几何指纹（按最小键边长的 1/8 量化，微亚像素浮点抖动不触发缓存失效）。 */
    fun computeGeometryFingerprint(sortedKeys: List<GlidePhysicalKey>): Long {
        if (sortedKeys.isEmpty()) return 0L
        val widths = FloatArray(sortedKeys.size) { sortedKeys[it].rect.width }.apply { sort() }
        val heights = FloatArray(sortedKeys.size) { sortedKeys[it].rect.height }.apply { sort() }
        val scale = min(widths[widths.size / 2], heights[heights.size / 2]).coerceAtLeast(1f)
        var h = -0x340d631b7bdddcdbL // FNV-1a 64-bit offset basis
        fun mix(v: Long) {
            h = (h xor v) * 0x100000001b3L
        }
        mix(sortedKeys.size.toLong())
        for (k in sortedKeys) {
            for (ch in k.id) mix(ch.code.toLong())
            mix(0xFFL)
            for (ch in k.codes) mix(ch.code.toLong())
            mix(k.tapCode.code.toLong())
            val qx = ((k.rect.x + k.rect.width * 0.5f) / scale * 8f).roundToInt().toLong()
            val qy = ((k.rect.y + k.rect.height * 0.5f) / scale * 8f).roundToInt().toLong()
            val qw = (k.rect.width / scale * 8f).roundToInt().toLong()
            val qh = (k.rect.height / scale * 8f).roundToInt().toLong()
            mix(qx); mix(qy); mix(qw); mix(qh)
        }
        return h
    }

    private fun computeFullFingerprint(geomFp: Long, schemeId: String, lexicon: List<String>): Long {
        var h = geomFp
        fun mix(v: Long) {
            h = (h xor v) * 0x100000001b3L
        }
        for (ch in schemeId) mix(ch.code.toLong())
        mix(lexicon.size.toLong())
        if (lexicon.isNotEmpty()) {
            for (ch in lexicon[0]) mix(ch.code.toLong())
            for (ch in lexicon[lexicon.size / 2]) mix(ch.code.toLong())
            for (ch in lexicon[lexicon.size - 1]) mix(ch.code.toLong())
        }
        return h
    }

    private fun extractGeometry(fingerprint: Long, specs: List<GlidePhysicalKey>): GeometryExtract {
        val n = specs.size
        val widths = FloatArray(n) { specs[it].rect.width }.apply { sort() }
        val heights = FloatArray(n) { specs[it].rect.height }.apply { sort() }
        val medianW = widths[n / 2]
        val medianH = heights[n / 2]

        // 按纵向中心聚类出行，用于精确提取同排邻键距、行距与分体中缝。
        val rowClusters = clusterRows(specs, medianH)

        // 先收集所有同排相邻按键的中心距与净空隙。
        val sameRowCenterSteps = ArrayList<Float>()
        val sameRowClearGaps = ArrayList<Triple<Float, Float, Float>>() // (gapWidth, leftRightEdge, rightLeftEdge)
        for (row in rowClusters) {
            val byX = row.sortedBy { it.rect.x + it.rect.width * 0.5f }
            for (i in 0 until byX.size - 1) {
                val a = byX[i].rect
                val b = byX[i + 1].rect
                val step = (b.x + b.width * 0.5f) - (a.x + a.width * 0.5f)
                val clearGap = b.x - (a.x + a.width)
                if (step > 0.5f) sameRowCenterSteps += step
                sameRowClearGaps += Triple(clearGap, a.x + a.width, b.x)
            }
        }

        // 检测分体键盘中央隔离带：若多行在键盘水平中区附近都存在显著大于常规键宽的空白间隙，则识别为分体中缝。
        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY
        for (k in specs) {
            minLeft = min(minLeft, k.rect.x)
            minTop = min(minTop, k.rect.y)
            maxRight = max(maxRight, k.rect.x + k.rect.width)
            maxBottom = max(maxBottom, k.rect.y + k.rect.height)
        }
        val boardSpanW = (maxRight - minLeft).coerceAtLeast(1f)
        val midBandLo = minLeft + boardSpanW * 0.22f
        val midBandHi = minLeft + boardSpanW * 0.78f

        val rowSplitGaps = ArrayList<Pair<Float, Float>>()
        for (row in rowClusters) {
            if (row.size < 2) continue
            val byX = row.sortedBy { it.rect.x + it.rect.width * 0.5f }
            var widestGap = 0f
            var gapL = 0f
            var gapR = 0f
            for (i in 0 until byX.size - 1) {
                val a = byX[i].rect
                val b = byX[i + 1].rect
                val rightEdge = a.x + a.width
                val leftEdge = b.x
                val clear = leftEdge - rightEdge
                val gapCenter = (rightEdge + leftEdge) * 0.5f
                if (clear > widestGap && gapCenter in midBandLo..midBandHi) {
                    widestGap = clear
                    gapL = rightEdge
                    gapR = leftEdge
                }
            }
            if (widestGap > medianW * 1.15f) {
                rowSplitGaps += gapL to gapR
            }
        }
        val hasSplit = rowSplitGaps.size >= min(2, rowClusters.count { it.size >= 2 }).coerceAtLeast(1) &&
            rowSplitGaps.isNotEmpty()
        val splitLeft = if (hasSplit) rowSplitGaps.map { it.first }.sorted()[rowSplitGaps.size / 2] else 0f
        val splitRight = if (hasSplit) rowSplitGaps.map { it.second }.sorted()[rowSplitGaps.size / 2] else 0f

        // 计算排除分体中缝后的真实局部列距 colPitch 与行距 rowPitch。
        val cleanColSteps = if (!hasSplit) sameRowCenterSteps else {
            val filtered = ArrayList<Float>()
            for (row in rowClusters) {
                val byX = row.sortedBy { it.rect.x + it.rect.width * 0.5f }
                for (i in 0 until byX.size - 1) {
                    val a = byX[i].rect
                    val b = byX[i + 1].rect
                    val aCx = a.x + a.width * 0.5f
                    val bCx = b.x + b.width * 0.5f
                    if (aCx < splitLeft && bCx > splitRight) continue
                    val step = bCx - aCx
                    if (step > 0.5f) filtered += step
                }
            }
            filtered.ifEmpty { sameRowCenterSteps }
        }
        val colPitch = if (cleanColSteps.isNotEmpty()) {
            cleanColSteps.sorted()[cleanColSteps.size / 2]
        } else medianW

        val rowCenters = rowClusters.map { row ->
            val ys = row.map { it.rect.y + it.rect.height * 0.5f }.sorted()
            ys[ys.size / 2]
        }.sorted()
        val rowSteps = rowCenters.zipWithNext { a, b -> b - a }.filter { it > 0.5f }.sorted()
        val rowPitch = if (rowSteps.isNotEmpty()) rowSteps[rowSteps.size / 2] else medianH

        // 特征单位：小键密排以列距为主，大键（如九键 3 列）融合宽高避免横向过宽稀释纵向位移。
        val isWideCellGrid = medianW > medianH * 1.45f && n <= 12
        val keyUnit = if (isWideCellGrid) (medianW + medianH) * 0.5f else medianW

        val activeBounds = LetterKeyRect(minLeft, minTop, maxRight - minLeft, maxBottom - minTop)
        val nonInputZones = ArrayList<LetterKeyRect>()
        if (hasSplit && splitRight > splitLeft) {
            nonInputZones += LetterKeyRect(splitLeft, minTop, splitRight - splitLeft, maxBottom - minTop)
        }

        // 为每个物理键分配唯一内部单字符 token：
        // 若所有按键都是单字符且互不重复，直接用该字符（与既有 26 键/九键模板完全兼容）；否则分配紧凑唯一 token。
        val uniqueSingle = specs.all { it.codes.length == 1 } &&
            specs.map { it.codes[0] }.distinct().size == n
        val uniqueTap = specs.all { it.tapCode != '\u0000' } &&
            specs.map { it.tapCode }.distinct().size == n
        val tokens = CharArray(n) { idx ->
            when {
                uniqueSingle -> specs[idx].codes[0]
                uniqueTap -> specs[idx].tapCode
                else -> (0x0100 + idx).toChar()
            }
        }

        // 扩展每个键的有效触摸边界（吸收半个键缝，不跨过分体中缝）。
        val padX = ((colPitch - medianW).coerceAtLeast(0f) * 0.5f).coerceAtMost(medianW * 0.22f)
        val padY = ((rowPitch - medianH).coerceAtLeast(0f) * 0.5f).coerceAtMost(medianH * 0.22f)
        val effectiveRects = specs.map { k ->
            var left = k.rect.x - padX
            var right = k.rect.x + k.rect.width + padX
            if (hasSplit) {
                val cx = k.rect.x + k.rect.width * 0.5f
                if (cx <= splitLeft) right = min(right, splitLeft)
                else if (cx >= splitRight) left = max(left, splitRight)
            }
            val top = k.rect.y - padY
            val bottom = k.rect.y + k.rect.height + padY
            LetterKeyRect(left, top, (right - left).coerceAtLeast(1f), (bottom - top).coerceAtLeast(1f))
        }

        // 构建按键邻接图（含相对方向、各向异性距离；跨分体中缝的两半区按键不视为误触邻键）。
        val neighbors = List(n) { i ->
            val a = specs[i].rect
            val ax = a.x + a.width * 0.5f
            val ay = a.y + a.height * 0.5f
            val edges = ArrayList<KeyNeighborEdge>()
            for (j in 0 until n) {
                if (i == j) continue
                val b = specs[j].rect
                val bx = b.x + b.width * 0.5f
                val by = b.y + b.height * 0.5f
                if (hasSplit && ((ax < splitLeft && bx > splitRight) || (bx < splitLeft && ax > splitRight))) continue
                val dx = bx - ax
                val dy = by - ay
                val euclid = hypot(dx, dy)
                if (euclid < 1e-3f) continue
                val meanW = max(colPitch, (a.width + b.width) * 0.5f)
                val meanH = max(rowPitch, (a.height + b.height) * 0.5f)
                val aniso = hypot(dx / meanW, dy / meanH)
                if (aniso <= 1.62f) {
                    val angle = atan2(dy, dx)
                    edges += KeyNeighborEdge(
                        keyIndex = j,
                        euclideanDist = euclid,
                        anisotropicDist = aniso,
                        dirCos = dx / euclid,
                        dirSin = dy / euclid,
                        angleRad = angle,
                    )
                }
            }
            edges.sortedBy { it.anisotropicDist }
        }

        // 预计算共线中间途经键位掩码（a -> b 的直线必经键 m）：消除写死的 3×3 九键表，任意布局自动检测直线途经键。
        val collinearMask = Array(n) { LongArray(n) }
        if (n <= 64) {
            for (a in 0 until n) {
                val ax = specs[a].rect.let { it.x + it.width * 0.5f }
                val ay = specs[a].rect.let { it.y + it.height * 0.5f }
                for (b in 0 until n) {
                    if (a == b) continue
                    val bx = specs[b].rect.let { it.x + it.width * 0.5f }
                    val by = specs[b].rect.let { it.y + it.height * 0.5f }
                    val vx = bx - ax
                    val vy = by - ay
                    val segLenSq = vx * vx + vy * vy
                    if (segLenSq < 1f) continue
                    var mask = 0L
                    for (m in 0 until n) {
                        if (m == a || m == b) continue
                        val mr = specs[m].rect
                        val mx = mr.x + mr.width * 0.5f
                        val my = mr.y + mr.height * 0.5f
                        val t = ((mx - ax) * vx + (my - ay) * vy) / segLenSq
                        if (t <= 0.14f || t >= 0.86f) continue
                        val px = ax + t * vx
                        val py = ay + t * vy
                        // 垂距小于该键半宽/半高的 0.58 倍，即直线穿过该键核心区。
                        val normPerp = hypot(
                            (mx - px) / (mr.width * 0.58f).coerceAtLeast(1f),
                            (my - py) / (mr.height * 0.58f).coerceAtLeast(1f),
                        )
                        if (normPerp <= 1.0f) {
                            mask = mask or (1L shl m)
                        }
                    }
                    collinearMask[a][b] = mask
                }
            }
        }

        return GeometryExtract(
            fingerprint = fingerprint,
            specs = specs,
            tokens = tokens,
            effectiveRects = effectiveRects,
            neighbors = neighbors,
            activeBounds = activeBounds,
            nonInputZones = nonInputZones,
            hasSplitGap = hasSplit,
            splitGapLeft = splitLeft,
            splitGapRight = splitRight,
            colPitch = colPitch,
            rowPitch = rowPitch,
            medianWidth = medianW,
            medianHeight = medianH,
            keyUnit = keyUnit,
            collinearMidMask = collinearMask,
        )
    }

    private fun clusterRows(specs: List<GlidePhysicalKey>, medianH: Float): List<List<GlidePhysicalKey>> {
        val sortedByY = specs.sortedBy { it.rect.y + it.rect.height * 0.5f }
        val rows = ArrayList<MutableList<GlidePhysicalKey>>()
        var currentCenterY = Float.NEGATIVE_INFINITY
        for (k in sortedByY) {
            val cy = k.rect.y + k.rect.height * 0.5f
            if (rows.isEmpty() || abs(cy - currentCenterY) > medianH * 0.52f) {
                rows += mutableListOf(k)
                currentCenterY = cy
            } else {
                val row = rows[rows.size - 1]
                row += k
                currentCenterY = row.map { it.rect.y + it.rect.height * 0.5f }.average().toFloat()
            }
        }
        return rows
    }

    private fun buildFullProfile(
        geom: GeometryExtract,
        schemeId: String,
        fullFp: Long,
        lexicon: List<String>,
    ): LayoutProfile {
        val n = geom.specs.size
        // 建立 ASCII 字符 -> 物理按键列表的快速反向表。
        val charBuckets = Array(128) { ArrayList<Int>(1) }
        for (i in 0 until n) {
            for (ch in geom.specs[i].codes) {
                if (ch.code in 0 until 128 && i !in charBuckets[ch.code]) {
                    charBuckets[ch.code] += i
                }
            }
        }
        val charToKeys = Array(128) { charBuckets[it].toIntArray() }

        // 统计字符使用分布 P(c)、同键连续转移概率 R(L) 与折叠物理轨迹碰撞密度（使用词频次序 Zipf 权重）。
        val charMass = DoubleArray(128)
        val keyBigramSame = DoubleArray(n)
        val keyBigramOut = DoubleArray(n)
        var totalBigramMass = 0.0
        var sameKeyBigramMass = 0.0

        // 轨迹冲突统计（取前 12,000 个高频词，兼顾全量分布代表性与 < 4ms 后台初始化开销）。
        val sampleLimit = min(lexicon.size, 12_000)
        val signatureCounts = HashMap<String, Int>(min(sampleLimit, 8192))
        val signatureMass = HashMap<String, Double>(min(sampleLimit, 8192))
        var encodableWordMass = 0.0

        val sigBuf = StringBuilder(16)
        for (rank in 0 until sampleLimit) {
            val word = lexicon[rank]
            if (word.isEmpty()) continue
            var valid = true
            for (ch in word) {
                if (ch.code !in 0 until 128 || charToKeys[ch.code].isEmpty()) {
                    valid = false
                    break
                }
            }
            if (!valid) continue
            val w = 1.0 / (rank + 10.0).pow(0.75)
            encodableWordMass += w

            sigBuf.setLength(0)
            var prevKey = -1
            for (idx in word.indices) {
                val c = word[idx].code
                val keysOfC = charToKeys[c]
                // 多个物理键（如双 G）按等权分摊先验质量；轨迹签名选首个主键以保持规范等价。
                val primaryK = keysOfC[0]
                charMass[c] += w
                if (prevKey >= 0) {
                    totalBigramMass += w
                    keyBigramOut[prevKey] += w
                    if (primaryK == prevKey) {
                        sameKeyBigramMass += w
                        keyBigramSame[primaryK] += w
                    }
                }
                if (sigBuf.isEmpty() || sigBuf[sigBuf.length - 1] != geom.tokens[primaryK]) {
                    sigBuf.append(geom.tokens[primaryK])
                }
                prevKey = primaryK
            }
            val sig = sigBuf.toString()
            signatureCounts[sig] = (signatureCounts[sig] ?: 0) + 1
            signatureMass[sig] = (signatureMass[sig] ?: 0.0) + w
        }

        // 若词表为空（单元测试等场景），按均匀字符先验兜底。
        var totalCharMass = charMass.sum()
        if (totalCharMass <= 0.0) {
            for (k in geom.specs) for (ch in k.codes) if (ch.code in 0 until 128) charMass[ch.code] += 1.0
            totalCharMass = charMass.sum().coerceAtLeast(1.0)
        }

        // 计算各键 P(k)、P(c | k)、H(C | k) 与布局总歧义熵 H(L) = sum_k P(k) H(C | k)。
        val keyMass = DoubleArray(n)
        for (i in 0 until n) {
            val codes = geom.specs[i].codes
            var km = 0.0
            for (ch in codes) {
                if (ch.code in 0 until 128) {
                    val share = charToKeys[ch.code].size.coerceAtLeast(1)
                    km += charMass[ch.code] / share
                }
            }
            keyMass[i] = km
        }
        val totalKeyMass = keyMass.sum().coerceAtLeast(1e-9)

        var layoutEntropyBits = 0.0
        val analyzedKeys = ArrayList<AnalyzedKey>(n)
        for (i in 0 until n) {
            val spec = geom.specs[i]
            val codesArr = spec.codes.toCharArray()
            val km = keyMass[i]
            val pk = (km / totalKeyMass).toFloat()
            val condProbs = FloatArray(codesArr.size)
            var hKey = 0.0
            if (codesArr.size == 1) {
                condProbs[0] = 1f
                hKey = 0.0
            } else if (km > 1e-12) {
                for (ci in codesArr.indices) {
                    val ch = codesArr[ci]
                    val share = if (ch.code in 0 until 128) charToKeys[ch.code].size.coerceAtLeast(1) else 1
                    val pc = if (ch.code in 0 until 128) (charMass[ch.code] / share) / km else 0.0
                    condProbs[ci] = pc.toFloat()
                    if (pc > 1e-9) hKey -= pc * (ln(pc) / LN2)
                }
            } else {
                val uniform = 1f / codesArr.size.coerceAtLeast(1)
                for (ci in codesArr.indices) condProbs[ci] = uniform
                hKey = ln(codesArr.size.toDouble()) / LN2
            }
            layoutEntropyBits += pk * hKey
            val intraRepeat = if (keyBigramOut[i] > 1e-9) {
                (keyBigramSame[i] / keyBigramOut[i]).toFloat().coerceIn(0f, 1f)
            } else if (codesArr.size > 1) {
                (1f / n.coerceAtLeast(1)).coerceAtMost(0.15f)
            } else 0.01f

            val r = spec.rect
            analyzedKeys += AnalyzedKey(
                index = i,
                id = spec.id,
                token = geom.tokens[i],
                tapCode = spec.tapCode,
                codes = codesArr,
                rect = r,
                effectiveTouchRect = geom.effectiveRects[i],
                centerX = r.x + r.width * 0.5f,
                centerY = r.y + r.height * 0.5f,
                width = r.width,
                height = r.height,
                neighbors = geom.neighbors[i],
                usageProb = pk,
                charGivenKeyProbs = condProbs,
                keyEntropyBits = hKey.toFloat(),
                intraKeyRepeatProb = intraRepeat,
            )
        }

        val repeatRate = if (totalBigramMass > 1e-9) {
            (sameKeyBigramMass / totalBigramMass).toFloat().coerceIn(0f, 1f)
        } else 0f

        var collidedMass = 0.0
        var weightedDensitySum = 0.0
        var shortMass = 0.0
        var shortDensitySum = 0.0
        val densities = IntArray(signatureCounts.size)
        var di = 0
        for ((sig, count) in signatureCounts) {
            densities[di++] = count
            val m = signatureMass[sig] ?: 0.0
            if (count > 1) collidedMass += m
            weightedDensitySum += m * count
            if (sig.length <= 2) {
                shortMass += m
                shortDensitySum += m * count
            }
        }
        densities.sort()
        val collisionRate = if (encodableWordMass > 1e-9) (collidedMass / encodableWordMass).toFloat().coerceIn(0f, 1f) else 0f
        val meanDensity = if (encodableWordMass > 1e-9) (weightedDensitySum / encodableWordMass).toFloat() else 1f
        val p90Density = if (densities.isNotEmpty()) densities[((densities.size - 1) * 0.90).toInt()].toFloat() else 1f
        val shortDensity = if (shortMass > 1e-9) (shortDensitySum / shortMass).toFloat() else meanDensity

        val baseWeights = deriveBaseWeights(
            ambiguityBits = layoutEntropyBits.toFloat(),
            repeatProb = repeatRate,
            collisionRate = collisionRate,
        )

        return LayoutProfile(
            schemeId = schemeId,
            geometryFingerprint = geom.fingerprint,
            fullFingerprint = fullFp,
            keys = analyzedKeys,
            activeBounds = geom.activeBounds,
            nonInputZones = geom.nonInputZones,
            hasSplitGap = geom.hasSplitGap,
            splitGapLeft = geom.splitGapLeft,
            splitGapRight = geom.splitGapRight,
            colPitch = geom.colPitch,
            rowPitch = geom.rowPitch,
            medianKeyWidth = geom.medianWidth,
            medianKeyHeight = geom.medianHeight,
            keyUnit = geom.keyUnit,
            ambiguityEntropyBits = layoutEntropyBits.toFloat(),
            sameKeyRepeatProb = repeatRate,
            trajectoryCollisionRate = collisionRate,
            meanCandidateDensity = meanDensity,
            p90CandidateDensity = p90Density,
            shortTrajectoryDensity = shortDensity,
            baseWeights = baseWeights,
            charToKeys = charToKeys,
            collinearMidMask = geom.collinearMidMask,
        )
    }

    /**
     * 基于布局信息熵 H(L)、同键连续概率 R(L) 与轨迹冲突率 C(L) 的连续数学映射：
     * - H(L)=0 (26 键/单字母自建)：几何形状 (~35%) + 键位 (~20%) 主导；
     * - H(L)≈0.85 (14/17/18 键)：几何与序列概率、语言模型均衡；
     * - H(L)≈1.72 (九键)：语言模型与上下文 (~35%) + 同键重复推断 (~20%) 主导。
     */
    internal fun deriveBaseWeights(
        ambiguityBits: Float,
        repeatProb: Float,
        collisionRate: Float,
    ): AdaptiveFusionWeights {
        val hNorm = (ambiguityBits / 1.35f).coerceIn(0f, 1f)
        val rNorm = (repeatProb / 0.26f).coerceIn(0f, 1f)
        val cNorm = collisionRate.coerceIn(0f, 1f)
        val ambiguitySignal = (0.55f * hNorm + 0.25f * rNorm + 0.20f * cNorm).coerceIn(0f, 1f)

        val rawShape = 0.35f - 0.20f * ambiguitySignal
        val rawPos = 0.20f - 0.10f * ambiguitySignal
        val rawKin = 0.15f
        val rawRepeat = 0.05f + 0.15f * max(hNorm, rNorm)
        val rawLm = 0.20f + 0.15f * ambiguitySignal
        val rawPersonal = 0.05f

        val sum = (rawShape + rawPos + rawKin + rawRepeat + rawLm + rawPersonal).coerceAtLeast(1e-5f)
        return AdaptiveFusionWeights(
            geometricShape = rawShape / sum,
            keyPosition = rawPos / sum,
            kinematicsAndTurn = rawKin / sum,
            sameKeyRepeat = rawRepeat / sum,
            languageAndContext = rawLm / sum,
            personalization = rawPersonal / sum,
        )
    }

    internal fun clearCachesForTest() {
        synchronized(geometryCache) { geometryCache.clear() }
        synchronized(profileCache) { profileCache.clear() }
    }
}
