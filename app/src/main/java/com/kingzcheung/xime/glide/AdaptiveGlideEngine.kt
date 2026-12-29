package com.kingzcheung.xime.glide

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 滑行解码消融与运行配置：
 * - 生产环境默认使用 [FULL]（对应消融实验 G：全部专家与动态校准融合开启）；
 * - 测试与评测矩阵可直接切换 [A_BASELINE] 至 [G_ALL_COMBINED]，确保消融实验 100% 运行真实生产代码。
 */
data class GlideDecodeOptions(
    val enableLayoutAdaptation: Boolean = true,
    val enableTargetKeyCorrection: Boolean = true,
    val enableSameKeyRepeatProb: Boolean = true,
    val enableDynamicFusion: Boolean = true,
    val enableNeuralExpert: Boolean = true,
    val neverDropValidGlide: Boolean = true,
) {
    companion object {
        val A_BASELINE = GlideDecodeOptions(
            enableLayoutAdaptation = false,
            enableTargetKeyCorrection = false,
            enableSameKeyRepeatProb = false,
            enableDynamicFusion = false,
            enableNeuralExpert = false,
            neverDropValidGlide = false,
        )
        val B_LAYOUT_ADAPTIVE = GlideDecodeOptions(
            enableLayoutAdaptation = true,
            enableTargetKeyCorrection = false,
            enableSameKeyRepeatProb = false,
            enableDynamicFusion = false,
            enableNeuralExpert = false,
            neverDropValidGlide = true,
        )
        val C_GLIDE_ERROR_CORRECTION = GlideDecodeOptions(
            enableLayoutAdaptation = true,
            enableTargetKeyCorrection = true,
            enableSameKeyRepeatProb = false,
            enableDynamicFusion = false,
            enableNeuralExpert = false,
            neverDropValidGlide = true,
        )
        val D_PROB_REPEAT_DECODER = GlideDecodeOptions(
            enableLayoutAdaptation = true,
            enableTargetKeyCorrection = true,
            enableSameKeyRepeatProb = true,
            enableDynamicFusion = false,
            enableNeuralExpert = false,
            neverDropValidGlide = true,
        )
        val E_DYNAMIC_FUSION = GlideDecodeOptions(
            enableLayoutAdaptation = true,
            enableTargetKeyCorrection = true,
            enableSameKeyRepeatProb = true,
            enableDynamicFusion = true,
            enableNeuralExpert = false,
            neverDropValidGlide = true,
        )
        val F_NEURAL_EXPERT = GlideDecodeOptions(
            enableLayoutAdaptation = false,
            enableTargetKeyCorrection = false,
            enableSameKeyRepeatProb = false,
            enableDynamicFusion = false,
            enableNeuralExpert = true,
            neverDropValidGlide = true,
        )
        val G_ALL_COMBINED = GlideDecodeOptions()
        val FULL = G_ALL_COMBINED
    }
}

/**
 * 物理键空间几何 DTW 专家（支持任意合并键、九键、分体与自建布局）：
 * 将词典词映射为折叠物理键序列 collapse(K(word))，每种独特物理折线只算一次 DTW，再展开同折线的词典候选与词频先验。
 */
internal class LayoutShapeExpert private constructor(
    val fingerprint: Long,
    private val profile: LayoutProfile,
    private val shapeDecoder: GlideDecoder,
    private val wordsBySignature: Map<String, List<WordEntry>>,
    private val tokenToPrimaryCode: Map<Char, Char>,
) {
    internal data class WordEntry(val word: String, val priorNorm: Float)

    fun decode(
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray?,
        relaxed: Boolean = false,
        limit: Int = 12,
    ): List<GlideCandidate> {
        val sigLimit = if (profile.hasMultiLetterKeys) max(limit * 2, 20) else limit
        val rawSigs = if (relaxed) {
            shapeDecoder.decodeRelaxed(xs, ys, limit = sigLimit, ts = ts)
        } else {
            shapeDecoder.decode(xs, ys, limit = sigLimit, ts = ts)
        }
        if (rawSigs.isEmpty()) return emptyList()

        // 单字母且无重复物理键的布局：token 串即原编码词，直接返回（保留完整 listed / unlisted 标记）。
        if (!profile.hasMultiLetterKeys && wordsBySignature.isEmpty()) {
            return rawSigs
        }

        val priorWeight = profile.scoringProfile.priorWeight
        val perBucketCap = when {
            profile.ambiguityEntropyBits >= 1.15f -> 12
            profile.hasMultiLetterKeys -> 8
            else -> 4
        }
        val expanded = LinkedHashMap<String, GlideCandidate>(limit * 2)
        for (sigCand in rawSigs) {
            val sigKey = GlideDecoder.collapseRepeats(sigCand.word)
            val bucket = wordsBySignature[sigKey]
            if (bucket != null) {
                var taken = 0
                for (entry in bucket) {
                    if (taken >= perBucketCap) break
                    val cost = sigCand.shape + entry.priorNorm * priorWeight
                    val prev = expanded[entry.word]
                    if (prev == null || cost < prev.cost) {
                        expanded[entry.word] = GlideCandidate(
                            word = entry.word,
                            cost = cost,
                            shape = sigCand.shape,
                            listed = true,
                        )
                    }
                    taken++
                }
            } else if (!sigCand.listed) {
                // 音节级连划生成的物理 token 串映射回代表拼写
                val mapped = buildString(sigCand.word.length) {
                    for (ch in sigCand.word) append(tokenToPrimaryCode[ch] ?: ch)
                }
                if (mapped.isNotEmpty() && mapped !in expanded) {
                    expanded[mapped] = sigCand.copy(word = mapped, listed = false)
                }
            }
        }
        return expanded.values
            .sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word })
            .take(limit)
    }

    companion object {
        private const val MAX_CACHE = 16
        private val cache = object : LinkedHashMap<Long, LayoutShapeExpert>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, LayoutShapeExpert>?): Boolean =
                size > MAX_CACHE
        }

        fun getOrBuild(
            profile: LayoutProfile,
            words: List<String>,
            syllables: List<String>? = null,
            phrases: (() -> GlidePhrases?)? = null,
            singleSyllableRankFactor: Double = 1.0,
            syllableCountByEntry: IntArray? = null,
        ): LayoutShapeExpert {
            val fp = profile.fullFingerprint xor singleSyllableRankFactor.toBits()
            synchronized(cache) {
                cache[fp]?.let { return it }
            }
            val built = build(profile, fp, words, syllables, phrases, singleSyllableRankFactor, syllableCountByEntry)
            synchronized(cache) {
                cache[fp] = built
            }
            return built
        }

        private fun build(
            profile: LayoutProfile,
            fp: Long,
            words: List<String>,
            syllables: List<String>?,
            phrases: (() -> GlidePhrases?)?,
            singleSyllableRankFactor: Double,
            syllableCountByEntry: IntArray?,
        ): LayoutShapeExpert {
            val minPath = if (profile.ambiguityEntropyBits >= 1.15f) T9Glide.MIN_PATH else {
                // 宽扁或高窄按键自适应最小滑行门限，确保双键短音节（de、ni、si）不被拒之门外
                val aspect = (profile.rowPitch / profile.colPitch.coerceAtLeast(1f)).coerceIn(0.55f, 1.8f)
                val maxMinPath = GlideDecoder.MIN_PATH_KEYS.coerceAtLeast(0.42f)
                min(GlideDecoder.MIN_PATH_KEYS, 0.62f * aspect).coerceAtLeast(0.42f).coerceAtMost(maxMinPath)
            }
            val tokenToCode = profile.keys.associate { it.token to it.codes[0] }

            // 若每个键都是唯一单字符（标准/乱序/蜂窝/ClearFlow 26 键或 17 键乱序十七），直接走原词模板加速。
            val isDirectOneToOne = !profile.hasMultiLetterKeys &&
                profile.keys.all { it.token == it.codes[0] } &&
                profile.keys.map { it.codes[0] }.distinct().size == profile.keyCount

            if (isDirectOneToOne) {
                val usableWords = words.filter { profile.canEncode(it) }
                val usableSyls = syllables?.filter { profile.canEncode(it) }
                val dec = GlideDecoder(
                    keyboard = profile.tokenKeyboard,
                    words = usableWords,
                    maxEndpoint = profile.scoringProfile.maxEndpoint,
                    syllables = usableSyls,
                    minPath = minPath,
                    phrases = phrases,
                    profile = profile.scoringProfile,
                )
                return LayoutShapeExpert(fp, profile, dec, emptyMap(), tokenToCode)
            }

            // 合并键、九键或含分体重复键的布局：在折叠物理键签名空间建立唯一几何模板，并维护每个签名对应的排序词桶。
            val logMax = ln((words.size.coerceAtLeast(1) + 2.0)).toFloat().coerceAtLeast(1f)
            val buckets = LinkedHashMap<String, ArrayList<WordEntry>>(min(words.size, 16_384))
            words.forEachIndexed { rank, word ->
                val sig = profile.collapsedPhysicalSignature(word) ?: return@forEachIndexed
                val isSingle = syllableCountByEntry != null &&
                    rank < syllableCountByEntry.size &&
                    syllableCountByEntry[rank] == 1
                val effRank = if (isSingle) rank * singleSyllableRankFactor else rank.toDouble()
                val prior = (ln(effRank + 2.0).toFloat() / logMax).coerceIn(0f, 1.35f)
                val list = buckets.getOrPut(sig) { ArrayList(4) }
                list += WordEntry(word, prior)
            }
            for (list in buckets.values) {
                if (list.size > 1) list.sortBy { it.priorNorm }
            }
            // 按各桶最高词频词排序代表签名，使 GlideDecoder 的 LB_Keogh 剪枝与先验顺序完全一致。
            val orderedSignatures = buckets.entries
                .sortedBy { it.value.firstOrNull()?.priorNorm ?: Float.MAX_VALUE }
                .map { it.key }
            val tokenSyllables = syllables?.mapNotNull { profile.physicalTokenString(it) }?.distinct()

            val dec = GlideDecoder(
                keyboard = profile.tokenKeyboard,
                words = orderedSignatures,
                maxEndpoint = profile.scoringProfile.maxEndpoint,
                syllables = tokenSyllables,
                minPath = minPath,
                phrases = null,
                profile = profile.scoringProfile,
            )
            return LayoutShapeExpert(fp, profile, dec, buckets, tokenToCode)
        }
    }
}

/**
 * 多专家分数校准与动态融合器：
 * - 将几何形状 DTW 专家、目标键概率序列专家与兼容神经专家统一校准到归一化负对数似然代价空间；
 * - 依据 [LayoutProfile] 的编码歧义熵 H(L)、同键连按率 R(L)、轨迹质量 Q(tau) 与神经置信裕度动态分配权重；
 * - 保护强竞争备选路径（不让单一专家的尾部候选截断另一专家的高分亚军），并输出校准置信度 [GlideCandidate.confidence]。
 */
internal object GlideDynamicFusion {
    fun fuse(
        profile: LayoutProfile,
        trajectory: AnalyzedTrajectory,
        shapeCandidates: List<GlideCandidate>,
        probCandidates: List<ProbabilisticCandidate>,
        neuralCandidates: List<CyGlideNeuralDecoder.NeuralCandidate>,
        lexiconPriorOf: (String) -> Float?,
        hasContext: Boolean,
        enableTargetKeyCorrection: Boolean,
        enableDynamicWeights: Boolean,
        limit: Int = 8,
    ): List<GlideCandidate> {
        // 超长一笔多词连划（> 28 键）：96 帧 CTC 分辨率受限，由几何+概率音节搜索主导。
        val geoTop = shapeCandidates.firstOrNull()
        val activeNeural = if (geoTop != null && !geoTop.listed &&
            GlideDecoder.collapseRepeats(geoTop.word).length > 28
        ) emptyList() else neuralCandidates

        if (shapeCandidates.isEmpty() && probCandidates.isEmpty() && activeNeural.isEmpty()) {
            return emptyList()
        }

        val weights = if (enableDynamicWeights) {
            profile.baseWeights.modulateForTrajectory(trajectory.trajectoryQuality, hasContext)
        } else {
            profile.baseWeights
        }

        val shapeMap = HashMap<String, GlideCandidate>(shapeCandidates.size * 2)
        for (c in shapeCandidates) shapeMap[c.word] = c
        val probMap = HashMap<String, ProbabilisticCandidate>(probCandidates.size * 2)
        for (c in probCandidates) probMap[c.word] = c
        val neuralMap = HashMap<String, CyGlideNeuralDecoder.NeuralCandidate>(activeNeural.size * 2)
        for (c in activeNeural) neuralMap[c.word] = c

        val allWords = LinkedHashSet<String>(shapeCandidates.size + probCandidates.size + activeNeural.size)
        for (c in activeNeural) allWords += c.word
        for (c in shapeCandidates) allWords += c.word
        for (c in probCandidates) allWords += c.word

        // 计算各专家校准几何等价分（越小越优，与 DTW shape 同量纲 [0.08, 1.60]）。
        val bestShape = shapeCandidates.minOfOrNull { it.shape } ?: 0.55f
        val worstShape = shapeCandidates.maxOfOrNull { it.shape } ?: (bestShape + 0.45f)
        val missingShapeFallback = min(worstShape + 0.12f, bestShape + (0.34f + 0.25f * trajectory.trajectoryQuality))

        val bestProb = probCandidates.minOfOrNull { it.acousticCost } ?: bestShape
        val worstProb = probCandidates.maxOfOrNull { it.acousticCost } ?: (bestProb + 0.40f)
        val missingProbStandalone = min(worstProb + 0.12f, bestProb + 0.36f)

        val topNeuralScore = activeNeural.firstOrNull()?.score ?: 0f
        val secondNeuralScore = activeNeural.getOrNull(1)?.score ?: (topNeuralScore - 2.5f)
        val neuralMarginNats = (topNeuralScore - secondNeuralScore).coerceAtLeast(0f)
        val lastNeuralScore = activeNeural.lastOrNull()?.score
        val worstNeuralCost = if (lastNeuralScore != null) {
            0.16f + ((topNeuralScore - lastNeuralScore).coerceIn(1.0f, 8.5f)) * CyGlideNeuralDecoder.NEURAL_NAT_SCALE
        } else 0.45f
        // 当几何拟合极紧（如真人清晰笔画 shape <= 0.35）时，神经未召回词的缺失代价保持温和上界，确保真前 3 不被截断！
        val missingNeuralCap = if (bestShape <= 0.35f && trajectory.trajectoryQuality >= 0.52f) 0.26f else 0.46f
        val missingNeuralFallback = min(worstNeuralCost + 0.05f, 0.16f + missingNeuralCap)

        val hasShape = shapeCandidates.isNotEmpty()
        val hasProb = probCandidates.isNotEmpty()
        val hasNeural = activeNeural.isNotEmpty()

        val sloppySignal = max(
            ((bestShape - 0.34f) / 0.38f).coerceIn(0f, 1f),
            ((0.55f - trajectory.trajectoryQuality) / 0.38f).coerceIn(0f, 1f),
        )
        val maxDwell = trajectory.dwellEvidence.maxOrNull()?.coerceAtLeast(0f) ?: 0f

        val colSpanRatio = profile.colPitch / profile.activeBounds.width.coerceAtLeast(1f)
        val wideGridFactor = ((colSpanRatio - 0.21f) / 0.12f).coerceIn(0f, 1f)

        // 声学/轨迹通道内部权重归一化（大键无神经模型时以连续 32 点折线为主、槽位概率仅做同线与停留微调！）
        var wShape = if (hasShape) (weights.geometricShape + 0.60f * weights.keyPosition) * (1f + 0.85f * wideGridFactor) else 0f
        var wProb = if (hasProb) {
            val baseFactor = if (enableDynamicWeights) {
                (0.36f + 0.45f * sloppySignal * (1f - 0.80f * wideGridFactor) + 0.30f * maxDwell)
            } else 0.38f
            val wideDamp = 1f - 0.58f * wideGridFactor
            (weights.kinematicsAndTurn + 0.40f * weights.keyPosition + weights.sameKeyRepeat) * baseFactor * wideDamp
        } else 0f
        var wNeural = if (hasNeural) {
            val boost = 0.42f + 0.52f * (if (enableDynamicWeights) sloppySignal else 0.30f) +
                0.06f * neuralMarginNats.coerceAtMost(4f)
            boost
        } else 0f

        if (enableDynamicWeights && sloppySignal > 0.08f && hasNeural) {
            wShape *= (1f - 0.70f * sloppySignal).coerceAtLeast(0.18f)
            wNeural *= (1f + 0.45f * sloppySignal)
        } else if (enableDynamicWeights && sloppySignal > 0.12f && hasProb && wideGridFactor < 0.25f) {
            wShape *= (1f - 0.35f * sloppySignal).coerceAtLeast(0.55f)
        }

        val acousticWeightSum = (wShape + wProb + wNeural).coerceAtLeast(1e-5f)
        wShape /= acousticWeightSum
        wProb /= acousticWeightSum
        wNeural /= acousticWeightSum

        // 双层先验解耦：
        // 1) 异线之间（不同物理折线签名 sigma）：使用低异线先验权重 crossPriorW（九键 ~0.055、26 键 ~0.20），确保真实 2D 折线不被高频异线词淹没；
        // 2) 同线词桶内部（相同物理折线签名，几何零区分度）：使用随歧义熵 H(L) 自动升高的同线语言模型权重 intraBucketPriorW（26 键 ~0.20 -> 14 键 ~0.34 -> 九键 ~0.48），
        //    彻底杜绝低频同线词（如面膜 642666）借微小噪声压过高频整词（你好 64426）！
        val basePriorW = profile.scoringProfile.priorWeight
        val crossPriorW = if (enableDynamicWeights) {
            basePriorW * (1f + 0.45f * sloppySignal * (1f - 0.85f * wideGridFactor) + (if (hasContext) 0.25f else 0f))
        } else basePriorW
        val intraBucketPriorW = max(
            crossPriorW,
            (0.20f + 0.28f * profile.normalizedAmbiguity) * (if (hasContext) 1.15f else 1f),
        )

        // 先提取每个候选词的先验与物理折线签名桶最优先验 P_min(sigma)
        val wordPriors = HashMap<String, Float>(allWords.size * 2)
        val wordSigs = HashMap<String, String>(allWords.size * 2)
        val bucketMinPrior = HashMap<String, Float>(allWords.size)
        for (word in allWords) {
            val sc = shapeMap[word]
            val pc = probMap[word]
            val nc = neuralMap[word]
            val listed = (sc?.listed == true) || (pc?.listed == true) || (nc?.listed == true)
            val shapePrior = if (sc != null) {
                val pw = basePriorW.coerceAtLeast(0.04f)
                ((sc.cost - sc.shape) / pw).coerceIn(0f, 1.35f)
            } else null
            val pr = pc?.priorNorm ?: shapePrior ?: lexiconPriorOf(word) ?: (if (listed) 0.55f else 1.25f)
            wordPriors[word] = pr
            val sig = profile.straightPhysicalSignature(word) ?: profile.collapsedPhysicalSignature(word) ?: word
            wordSigs[word] = sig
            val prevMin = bucketMinPrior[sig]
            if (prevMin == null || pr < prevMin) bucketMinPrior[sig] = pr
        }

        data class ScoredItem(
            val word: String,
            val fusedCost: Float,
            val pureShape: Float,
            val listed: Boolean,
            val expertHits: Int,
            val top2Agreements: Int,
        )

        val shapeTop2 = shapeCandidates.take(2).mapTo(HashSet()) { it.word }
        val probTop2 = probCandidates.take(2).mapTo(HashSet()) { it.word }
        val neuralTop2 = activeNeural.take(2).mapTo(HashSet()) { it.word }

        val scored = ArrayList<ScoredItem>(allWords.size)
        for (word in allWords) {
            val sc = shapeMap[word]
            val pc = probMap[word]
            val nc = neuralMap[word]

            val calShape = sc?.shape ?: missingShapeFallback
            // 零点对齐校准：将槽位概率代价平移对齐到 bestShape 零点，防止 pc 绝对零点偏低（~0.02 vs ~0.25）人工拉偏连续曲线命中词！
            val calProb = when {
                pc != null -> bestShape + (pc.acousticCost - bestProb).coerceAtLeast(0f) * 0.65f
                sc != null -> sc.shape + 0.045f
                else -> bestShape + (missingProbStandalone - bestProb).coerceAtLeast(0.18f) * 0.65f
            }
            val calNeural = if (nc != null) {
                bestShape + (topNeuralScore - nc.score).coerceAtLeast(0f) * CyGlideNeuralDecoder.NEURAL_NAT_SCALE
            } else {
                bestShape + missingNeuralCap
            }

            val listed = (sc?.listed == true) || (pc?.listed == true) || (nc?.listed == true)
            val priorNorm = wordPriors[word] ?: (if (listed) 0.55f else 1.25f)
            val sig = wordSigs[word] ?: word
            val minBucketPrior = bucketMinPrior[sig] ?: priorNorm
            val priorCost = crossPriorW * minBucketPrior + intraBucketPriorW * (priorNorm - minBucketPrior).coerceAtLeast(0f)

            var hits = 0
            if (sc != null) hits++
            if (pc != null) hits++
            if (nc != null) hits++

            var top2Agree = 0
            if (word in shapeTop2) top2Agree++
            if (word in probTop2) top2Agree++
            if (word in neuralTop2) top2Agree++

            val consensusBonus = when {
                top2Agree >= 3 -> 0.038f
                top2Agree == 2 -> 0.020f
                hits >= 2 -> 0.008f
                else -> 0f
            }

            // Stage C 运动学目标键专用纠错：对漏掉高置信大转角拐点的候选加罚，对擦角多余非共线途经键加罚
            val kinematicPenalty = if (enableTargetKeyCorrection) {
                scoreCandidateKinematics(profile, trajectory, word)
            } else 0f

            // Stage D 中段真实停留同键连按额外正证据奖励（排除首尾起落指帧，仅看轨迹中段真实减速）
            val midStart = (trajectory.dwellEvidence.size / 5).coerceAtLeast(1)
            val midEnd = (trajectory.dwellEvidence.size * 4 / 5).coerceAtLeast(midStart)
            var midMaxDwell = 0f
            for (fi in midStart until min(midEnd, trajectory.dwellEvidence.size)) {
                if (trajectory.dwellEvidence[fi] > midMaxDwell) midMaxDwell = trajectory.dwellEvidence[fi]
            }
            val dwellRepeatBonus = if (midMaxDwell > 0.22f && (pc?.repeatCount ?: countSameKeyTransitions(profile, word)) > 0) {
                0.032f * midMaxDwell
            } else 0f

            val acousticFused = wShape * calShape + wProb * calProb + wNeural * calNeural
            val fused = (acousticFused + priorCost + kinematicPenalty - consensusBonus - dwellRepeatBonus)
                .coerceAtLeast(0.01f)
            val pureGeometry = sc?.shape ?: ((pc?.acousticCost ?: fused) * 0.72f)
            scored += ScoredItem(word, fused, pureGeometry, listed, hits, top2Agree)
        }

        scored.sortWith(compareBy<ScoredItem> { it.fusedCost }.thenBy { it.word })
        if (scored.isEmpty()) return emptyList()

        // 校准各候选的置信度 [0, 1]
        val top1Cost = scored[0].fusedCost
        val top2Cost = scored.getOrNull(1)?.fusedCost ?: (top1Cost + 0.35f)
        val topMargin = (top2Cost - top1Cost).coerceAtLeast(0f)

        return scored.take(limit).mapIndexed { idx, item ->
            val nextCost = scored.getOrNull(idx + 1)?.fusedCost ?: (item.fusedCost + 0.25f)
            val localMargin = if (idx == 0) topMargin else (nextCost - item.fusedCost).coerceAtLeast(0f)
            val fitTightness = (1.12f - item.fusedCost).coerceIn(0f, 1f)
            val agreeBoost = (item.top2Agreements - 1).coerceAtLeast(0) * 0.14f + (if (item.listed) 0.08f else -0.10f)
            // 高歧义极短轨迹（如九键 2 键短划且无上下文）天然存在多词并列，置信度诚实反映歧义
            val shortAmbiguityDamp = if (profile.ambiguityEntropyBits >= 1.1f && trajectory.pathLengthInKeys < 1.35f && !hasContext) {
                0.28f
            } else 0f
            val z = -1.10f + 2.35f * fitTightness + 4.10f * min(localMargin, 0.45f) +
                0.60f * trajectory.trajectoryQuality + agreeBoost - shortAmbiguityDamp - idx * 0.25f
            val conf = (1f / (1f + exp(-z))).coerceIn(0.05f, 0.99f)
            GlideCandidate(
                word = item.word,
                cost = item.fusedCost,
                shape = item.pureShape,
                listed = item.listed,
                confidence = conf,
            )
        }
    }

    /**
     * 运动学目标键对齐校验（Stage C）：
     * 1) 若轨迹在中间产生高置信显著折角（>= 52° 且 slotActivation >= 0.80），候选词却完全未覆盖该折角邻域任何候选键，施加漏拐点惩罚；
     * 2) 若候选词包含非共线的擦边低目标概率键（peakProb < 0.09，非前后键直线必经），施加多余擦键惩罚。
     */
    private fun scoreCandidateKinematics(
        profile: LayoutProfile,
        trajectory: AnalyzedTrajectory,
        word: String,
    ): Float {
        if (word.isEmpty() || trajectory.slots.size < 2) return 0f
        val seq = ArrayList<Int>(word.length)
        for (ch in word) {
            val k = profile.primaryKeyForChar(ch)
            if (k >= 0 && seq.lastOrNull() != k) seq += k
        }
        if (seq.isEmpty()) return 0f

        var penalty = 0f
        for (slot in trajectory.slots) {
            if (slot.isStart || slot.isEnd || slot.slotActivationProb < 0.80f) continue
            val top = slot.hypotheses.firstOrNull() ?: continue
            if (top.turnAngleRad < 0.90f) continue
            val covered = slot.hypotheses.any { h ->
                (h.targetProb >= 0.10f || h.anisotropicDist <= 1.15f) && h.keyIndex in seq
            }
            if (!covered) penalty += 0.045f
        }
        for (i in 1 until seq.size - 1) {
            val prev = seq[i - 1]
            val cur = seq[i]
            val next = seq[i + 1]
            if (profile.isCollinearPassThrough(prev, cur, next)) continue
            if (trajectory.peakKeyTargetProb[cur] < 0.07f) {
                penalty += 0.032f
            }
        }
        return penalty.coerceAtMost(0.18f)
    }

    private fun countSameKeyTransitions(profile: LayoutProfile, word: String): Int {
        var count = 0
        var prev = -1
        for (ch in word) {
            val k = profile.primaryKeyForChar(ch)
            if (k >= 0 && k == prev) count++
            prev = k
        }
        return count
    }
}

/**
 * 布局自适应滑行识别主引擎：
 * 串联 [LayoutAnalyzer] -> [GlideKinematics] -> ([LayoutShapeExpert] + [ProbabilisticGlideDecoder] + [CyGlideNeuralDecoder])
 * -> [GlideDynamicFusion] -> 渐进式宽松解码兜底（永不静默丢弃有效滑行）。
 */
object AdaptiveGlideEngine {
    /**
     * 对任意布局上的单笔轨迹进行自适应识别。
     * @param physicalKeys 实际渲染出的物理按键列表（单字母键、合并键、九键数字键或自定义布局键）。
     * @param schemeId 输入方案标识（缓存键，如 "en"、"zh_full"、"zh_dp:double_pinyin_flypy"、"t9_full"）。
     * @param lexicon 当前方案的编码词典（按词频降序，精确字母或编码表示）。
     * @param syllables 可选的单音节编码表（供中文多音节词表外连划使用）。
     * @param phrases 可选的短语近邻扩展表。
     * @param singleSyllableRankFactor 单音节排名降权倍数（九键整词优先传 [T9Glide.SINGLE_SYLLABLE_RANK_FACTOR]）。
     * @param syllableCountByEntry 与 [lexicon] 下标对齐的音节数数组（配合 [singleSyllableRankFactor]）。
     * @param neuralDecode 可选的兼容布局神经专家回调（标准连续 26 键 QWERTY 上传入 [CyGlideNeuralDecoder]）。
     */
    fun decode(
        physicalKeys: List<GlidePhysicalKey>,
        schemeId: String,
        lexicon: List<String>,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray? = null,
        syllables: List<String>? = null,
        phrases: (() -> GlidePhrases?)? = null,
        hasContext: Boolean = false,
        singleSyllableRankFactor: Double = 1.0,
        syllableCountByEntry: IntArray? = null,
        neuralDecode: (() -> List<CyGlideNeuralDecoder.NeuralCandidate>)? = null,
        options: GlideDecodeOptions = GlideDecodeOptions.FULL,
        limit: Int = 8,
    ): List<GlideCandidate> {
        if (xs.size < 2 || ys.size < 2 || physicalKeys.size < 2 || lexicon.isEmpty()) return emptyList()

        // 消融基线 A / F（关闭 LayoutAnalyzer 自适应几何）：退回经典各向同性 GlideDecoder
        if (!options.enableLayoutAdaptation) {
            return decodeLegacyBaseline(
                physicalKeys = physicalKeys,
                lexicon = lexicon,
                syllables = syllables,
                phrases = phrases,
                xs = xs,
                ys = ys,
                ts = ts,
                singleSyllableRankFactor = singleSyllableRankFactor,
                syllableCountByEntry = syllableCountByEntry,
                neuralDecode = if (options.enableNeuralExpert) neuralDecode else null,
                neverDrop = options.neverDropValidGlide,
                limit = limit,
            )
        }

        val profile = LayoutAnalyzer.analyze(physicalKeys, schemeId, lexicon) ?: return emptyList()
        val trajectory = GlideKinematics.analyze(profile, xs, ys, ts)

        val minValidKeys = if (profile.ambiguityEntropyBits >= 1.15f) T9Glide.MIN_PATH else {
            min(GlideDecoder.MIN_PATH_KEYS, 0.50f)
        }
        if (trajectory.pathLengthInKeys < minValidKeys) return emptyList()

        val shapeExpert = LayoutShapeExpert.getOrBuild(
            profile = profile,
            words = lexicon,
            syllables = syllables,
            phrases = phrases,
            singleSyllableRankFactor = singleSyllableRankFactor,
            syllableCountByEntry = syllableCountByEntry,
        )
        val poolLimit = max(12, limit * 2)

        // 1. 几何形状专家：在清理钩尾后的轨迹（及显著偏手修正轨迹）上求解
        val evalXs = if (options.enableTargetKeyCorrection) trajectory.cleanedXs else xs
        val evalYs = if (options.enableTargetKeyCorrection) trajectory.cleanedYs else ys
        val evalTs = if (options.enableTargetKeyCorrection) trajectory.cleanedTs else ts

        var shapeCands = GlideLexicon.decodeTrimmingEnds(evalXs, evalYs, profile.keyUnit) { tx, ty ->
            shapeExpert.decode(tx, ty, ts = if (tx.size == evalXs.size) evalTs else null, relaxed = false, limit = poolLimit)
        }
        if (options.enableTargetKeyCorrection &&
            (abs(trajectory.handBiasX) > 1f || abs(trajectory.handBiasY) > 1f)
        ) {
            val (bx, by) = trajectory.biasCorrectedCoords()
            val biasCands = shapeExpert.decode(bx, by, ts = evalTs, relaxed = false, limit = poolLimit)
            val topBias = biasCands.firstOrNull()
            val topShape = shapeCands.firstOrNull()
            if (topBias != null && (topShape == null || topBias.cost + 0.02f < topShape.cost)) {
                shapeCands = mergeShapeLists(biasCands, shapeCands, poolLimit)
            }
        }

        // 2. 同键重复与多字母概率序列专家（Stage D 起开启，不让 C 阶段无重复展开误伤多字母布局）
        val runProbDecoder = options.enableSameKeyRepeatProb
        val lexTrie = if (runProbDecoder) {
            LexiconCsrTrie.getOrBuild(schemeId, lexicon, singleSyllableRankFactor, syllableCountByEntry)
        } else null
        val sylTrie = if (runProbDecoder && syllables != null) {
            LexiconCsrTrie.getOrBuild("$schemeId:syl", syllables)
        } else null

        var probCands = if (lexTrie != null) {
            ProbabilisticGlideDecoder.decode(
                profile = profile,
                trajectory = trajectory,
                lexiconTrie = lexTrie,
                syllableTrie = sylTrie,
                enableTargetKeyCorrection = options.enableTargetKeyCorrection,
                enableSameKeyRepeat = options.enableSameKeyRepeatProb,
                relaxed = false,
                limit = poolLimit,
            )
        } else emptyList()

        // 3. 兼容布局神经专家（标准连续 26 键 QWERTY）
        val neuralCands = if (options.enableNeuralExpert && neuralDecode != null) {
            neuralDecode.invoke()
        } else emptyList()

        // 4. 渐进式宽松解码（Task 六：有效滑行严格识别为空或极差时自动进入宽松解码，禁止静默丢弃！）
        var usedRelaxedFallback = false
        if (options.neverDropValidGlide && shapeCands.isEmpty() && probCands.isEmpty() && neuralCands.isEmpty()) {
            usedRelaxedFallback = true
            shapeCands = shapeExpert.decode(evalXs, evalYs, ts = evalTs, relaxed = true, limit = poolLimit)
            if (lexTrie != null) {
                probCands = ProbabilisticGlideDecoder.decode(
                    profile = profile,
                    trajectory = trajectory,
                    lexiconTrie = lexTrie,
                    syllableTrie = sylTrie,
                    enableTargetKeyCorrection = options.enableTargetKeyCorrection,
                    enableSameKeyRepeat = options.enableSameKeyRepeatProb,
                    relaxed = true,
                    limit = poolLimit,
                )
            }
        } else if (options.neverDropValidGlide && shapeCands.isEmpty() && trajectory.trajectoryQuality < 0.55f) {
            shapeCands = shapeExpert.decode(evalXs, evalYs, ts = evalTs, relaxed = true, limit = poolLimit)
        }

        val fused = GlideDynamicFusion.fuse(
            profile = profile,
            trajectory = trajectory,
            shapeCandidates = shapeCands,
            probCandidates = probCands,
            neuralCandidates = neuralCands,
            lexiconPriorOf = { word ->
                if (lexTrie != null) {
                    var node = 0
                    for (ch in word) {
                        node = lexTrie.findChild(node, ch)
                        if (node < 0) break
                    }
                    if (node > 0 && lexTrie.isWordEnd(node)) lexTrie.wordPrior[node] else null
                } else null
            },
            hasContext = hasContext,
            enableTargetKeyCorrection = options.enableTargetKeyCorrection,
            enableDynamicWeights = options.enableDynamicFusion,
            limit = limit,
        )

        if (fused.isNotEmpty()) {
            return if (!usedRelaxedFallback) fused else {
                // 仅靠宽松兜底命中的候选主动下调置信度上限，提示上层保留多候选与可编辑态，禁止盲目覆盖前词
                fused.map { it.copy(confidence = min(it.confidence, 0.38f)) }
            }
        }

        // 终极锚点退路（Stage 4）：若词典完全无任何词可匹配一条有效长轨迹，提取高置信起止与拐角目标键代表码作为低置信可编辑编码返回
        if (options.neverDropValidGlide && trajectory.pathLengthInKeys >= SHORT_GLIDE_TAP_KEYS) {
            val anchorSpelling = anchorFallbackSpelling(profile, trajectory)
            if (anchorSpelling.length >= 2) {
                return listOf(
                    GlideCandidate(
                        word = anchorSpelling,
                        cost = 1.65f,
                        shape = 1.65f,
                        listed = false,
                        confidence = 0.18f,
                    )
                )
            }
        }
        return emptyList()
    }

    private fun anchorFallbackSpelling(profile: LayoutProfile, trajectory: AnalyzedTrajectory): String {
        val sb = StringBuilder()
        var lastKey = -1
        for (slot in trajectory.slots) {
            if (!slot.isStart && !slot.isEnd && slot.slotActivationProb < 0.45f) continue
            val kIdx = slot.hypotheses.firstOrNull()?.keyIndex ?: continue
            if (kIdx != lastKey) {
                sb.append(profile.keys[kIdx].codes[0])
                lastKey = kIdx
            }
        }
        return sb.toString()
    }

    private fun mergeShapeLists(primary: List<GlideCandidate>, secondary: List<GlideCandidate>, limit: Int): List<GlideCandidate> {
        val map = LinkedHashMap<String, GlideCandidate>(primary.size + secondary.size)
        for (c in primary) map[c.word] = c
        for (c in secondary) {
            val prev = map[c.word]
            if (prev == null || c.cost < prev.cost) map[c.word] = c
        }
        return map.values.sortedWith(compareBy<GlideCandidate> { it.cost }.thenBy { it.word }).take(limit)
    }

    private fun abs(v: Float): Float = kotlin.math.abs(v)

    private fun decodeLegacyBaseline(
        physicalKeys: List<GlidePhysicalKey>,
        lexicon: List<String>,
        syllables: List<String>?,
        phrases: (() -> GlidePhrases?)?,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray?,
        singleSyllableRankFactor: Double = 1.0,
        syllableCountByEntry: IntArray? = null,
        neuralDecode: (() -> List<CyGlideNeuralDecoder.NeuralCandidate>)?,
        neverDrop: Boolean,
        limit: Int,
    ): List<GlideCandidate> {
        val widths = physicalKeys.map { it.rect.width }.sorted()
        val heights = physicalKeys.map { it.rect.height }.sorted()
        val unit = widths[widths.size / 2].coerceAtLeast(1f)
        val kh = heights[heights.size / 2].coerceAtLeast(1f)
        val centers = HashMap<Char, Pair<Float, Float>>()
        for (k in physicalKeys) {
            val cx = k.rect.x + k.rect.width * 0.5f
            val cy = k.rect.y + k.rect.height * 0.5f
            for (ch in k.codes) centers.putIfAbsent(ch, cx to cy)
        }
        val orderedLex = if (singleSyllableRankFactor > 1.0 && syllableCountByEntry != null) {
            lexicon.indices.sortedBy { rank ->
                if (rank < syllableCountByEntry.size && syllableCountByEntry[rank] == 1) rank * singleSyllableRankFactor else rank.toDouble()
            }.map { lexicon[it] }
        } else lexicon
        val kb = GlideKeyboard(unit, centers, keyHeight = kh)
        val dec = GlideDecoder(kb, orderedLex, syllables = syllables, phrases = phrases)
        val geo = if (neverDrop) {
            val trimmed = GlideLexicon.decodeTrimmingEnds(xs, ys, unit) { x, y -> dec.decode(x, y, limit = limit, ts = ts) }
            if (trimmed.isNotEmpty()) trimmed else dec.decodeRelaxed(xs, ys, limit = limit, ts = ts)
        } else {
            dec.decode(xs, ys, limit = limit, ts = ts)
        }
        val neural = neuralDecode?.invoke().orEmpty()
        return if (neural.isNotEmpty()) CyGlideNeuralDecoder.fuseCandidates(neural, geo, limit = limit) else geo
    }
}
