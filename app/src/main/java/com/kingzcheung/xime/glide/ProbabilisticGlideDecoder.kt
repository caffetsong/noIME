package com.kingzcheung.xime.glide

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 紧凑 CSR 词典前缀树（保留完整精确拼写，不折叠重复字母）：
 * - 适配任意编码字符集（含 'a'..'z' 与双拼 ';'）；
 * - 节点仅存整型父指针与单字符边，束搜索内零字符串拼接，仅对最终前 K 名回溯还原编码；
 * - 与具体键盘几何解耦，同一输入方案跨横竖屏、分体、14/18/26/九键与自定义布局直接共享同一份前缀树。
 */
internal class LexiconCsrTrie private constructor(
    val childStart: IntArray,
    val childChar: CharArray,
    val childNode: IntArray,
    val parentNode: IntArray,
    val edgeChar: CharArray,
    val wordPrior: FloatArray,
    val logMaxPrior: Float,
) {
    val nodeCount: Int get() = parentNode.size

    fun isWordEnd(node: Int): Boolean = !wordPrior[node].isNaN()

    /** 在节点 [node] 下二分或顺序查找字符 [ch] 的子节点；不存在返回 -1。 */
    fun findChild(node: Int, ch: Char): Int {
        var lo = childStart[node]
        var hi = childStart[node + 1] - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = childChar[mid]
            when {
                c < ch -> lo = mid + 1
                c > ch -> hi = mid - 1
                else -> return childNode[mid]
            }
        }
        return -1
    }

    /** 回溯还原节点 [node] 对应的精确编码字符串。 */
    fun spell(node: Int): String {
        var len = 0
        var cur = node
        while (cur > 0) {
            len++
            cur = parentNode[cur]
        }
        val buf = CharArray(len)
        cur = node
        var pos = len - 1
        while (cur > 0) {
            buf[pos--] = edgeChar[cur]
            cur = parentNode[cur]
        }
        return String(buf)
    }

    companion object {
        private const val MAX_CACHE = 16
        private val cache = object : LinkedHashMap<String, LexiconCsrTrie>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LexiconCsrTrie>?): Boolean =
                size > MAX_CACHE
        }

        fun getOrBuild(
            cacheKey: String,
            words: List<String>,
            singleSyllableRankFactor: Double = 1.0,
            syllableLengths: IntArray? = null,
        ): LexiconCsrTrie {
            val signature = "$cacheKey:${words.size}:${words.firstOrNull().orEmpty()}:${words.lastOrNull().orEmpty()}:$singleSyllableRankFactor"
            synchronized(cache) {
                cache[signature]?.let { return it }
            }
            val built = build(words, singleSyllableRankFactor, syllableLengths)
            synchronized(cache) {
                cache[signature] = built
            }
            return built
        }

        fun build(
            words: List<String>,
            singleSyllableRankFactor: Double = 1.0,
            syllableCountByEntry: IntArray? = null,
        ): LexiconCsrTrie {
            val estNodes = (words.size * 3).coerceIn(64, 160_000)
            val kids = ArrayList<HashMap<Char, Int>>(estNodes)
            val parents = ArrayList<Int>(estNodes)
            val edges = ArrayList<Char>(estNodes)
            val priors = ArrayList<Float>(estNodes)

            kids += HashMap()
            parents += -1
            edges += '\u0000'
            priors += Float.NaN

            val logMax = ln((words.size.coerceAtLeast(1) + 2.0)).toFloat().coerceAtLeast(1f)
            words.forEachIndexed { rank, word ->
                if (word.isEmpty() || word.length > GlideDecoder.MAX_WORD) return@forEachIndexed
                var node = 0
                for (ch in word) {
                    val map = kids[node]
                    var next = map[ch]
                    if (next == null) {
                        next = kids.size
                        map[ch] = next
                        kids += HashMap(2)
                        parents += node
                        edges += ch
                        priors += Float.NaN
                    }
                    node = next
                }
                val isSingle = syllableCountByEntry != null &&
                    rank < syllableCountByEntry.size &&
                    syllableCountByEntry[rank] == 1
                val effectiveRank = if (isSingle) rank * singleSyllableRankFactor else rank.toDouble()
                val prior = (ln(effectiveRank + 2.0).toFloat() / logMax).coerceIn(0f, 1.35f)
                if (priors[node].isNaN() || prior < priors[node]) {
                    priors[node] = prior
                }
            }

            val n = kids.size
            val childStart = IntArray(n + 1)
            for (i in 0 until n) childStart[i + 1] = childStart[i] + kids[i].size
            val totalEdges = childStart[n]
            val childChar = CharArray(totalEdges)
            val childNode = IntArray(totalEdges)
            for (i in 0 until n) {
                var at = childStart[i]
                val map = kids[i]
                if (map.isEmpty()) continue
                val sortedChars = map.keys.toCharArray().apply { sort() }
                for (c in sortedChars) {
                    childChar[at] = c
                    childNode[at] = map.getValue(c)
                    at++
                }
            }
            val parentArr = IntArray(n) { parents[it] }
            val edgeArr = CharArray(n) { edges[it] }
            val priorArr = FloatArray(n) { priors[it] }
            return LexiconCsrTrie(childStart, childChar, childNode, parentArr, edgeArr, priorArr, logMax)
        }
    }
}

/** 概率序列解码器的单条候选输出（携带纯轨迹负对数似然、同键重复次数与先验分）。 */
internal data class ProbabilisticCandidate(
    val word: String,
    val totalCost: Float,
    val acousticCost: Float,
    val priorNorm: Float,
    val repeatCount: Int,
    val listed: Boolean,
)

/**
 * 布局自适应多字母概率序列解码器：
 * - 直接在 [GlideKinematics] 提取的目标键竞争槽位序列上运行前缀树 Viterbi 束搜索；
 * - 逐键混合策略：单字母键 (H(C|k)=0) 确定性转移，多字母键 (H(C|k)>0，如 14/17/18 键合并键与九键 2..9) 动态展开合法字母空间；
 * - 零位移同键连续字母推断：依据按键内连续概率 R(k) 在同一槽位展开连续字母转移，不要求用户停顿或画圈（减速仅作额外正证据）；
 * - 支持缺失拐点邻键桥接（修复拐角抹平/欠冲）与高速直穿槽位零代价跳过（修复拐角/直线多键）。
 */
internal object ProbabilisticGlideDecoder {
    private const val BEAM_WIDTH = 72
    private const val OOV_BEAM_WIDTH = 36

    fun decode(
        profile: LayoutProfile,
        trajectory: AnalyzedTrajectory,
        lexiconTrie: LexiconCsrTrie,
        syllableTrie: LexiconCsrTrie? = null,
        enableTargetKeyCorrection: Boolean = true,
        enableSameKeyRepeat: Boolean = true,
        relaxed: Boolean = false,
        limit: Int = 12,
    ): List<ProbabilisticCandidate> {
        val slots = trajectory.slots
        if (slots.isEmpty()) return emptyList()

        val beamWidth = if (relaxed) BEAM_WIDTH + 24 else BEAM_WIDTH
        val results = decodeLexiconSlots(
            profile = profile,
            trajectory = trajectory,
            slots = slots,
            trie = lexiconTrie,
            enableTargetKeyCorrection = enableTargetKeyCorrection,
            enableSameKeyRepeat = enableSameKeyRepeat,
            relaxed = relaxed,
            beamWidth = beamWidth,
            limit = limit,
        )

        // 中文多音节连划词表外兜底：仅在主词表无命中，或超长多词轨迹（>= 9.5 键距）且词表拟合明显失配时才启动可循环音节搜索，
        // 严防双音节常规词（如 nihao/shuru）被 3 条词表外音节拼接串挤占前 3 候选！
        if (syllableTrie == null) return results
        val needOov = results.isEmpty() ||
            (trajectory.pathLengthInKeys >= 9.5f && (results.firstOrNull()?.acousticCost ?: 99f) > 0.65f)
        if (!needOov) return results

        val oov = decodeLoopableSyllableSlots(
            profile = profile,
            trajectory = trajectory,
            slots = slots,
            syllableTrie = syllableTrie,
            enableTargetKeyCorrection = enableTargetKeyCorrection,
            enableSameKeyRepeat = enableSameKeyRepeat,
            relaxed = relaxed,
            limit = if (results.isEmpty()) 3 else 1,
        )
        if (oov.isEmpty()) return results

        val merged = LinkedHashMap<String, ProbabilisticCandidate>(results.size + oov.size)
        for (c in results) merged[c.word] = c
        for (c in oov) {
            val prev = merged[c.word]
            if (prev == null) merged[c.word] = c
        }
        return merged.values.sortedWith(compareBy<ProbabilisticCandidate> { it.totalCost }.thenBy { it.word }).take(limit)
    }

    private class BeamTable(capacity: Int) {
        var nodes = IntArray(capacity)
        var lastKeys = IntArray(capacity)
        var costs = FloatArray(capacity)
        var repeats = IntArray(capacity)
        var emitted = IntArray(capacity)
        var size = 0
        private var hashSlots = IntArray(Integer.highestOneBit((capacity * 3).coerceAtLeast(16)) shl 1) { -1 }

        fun clear() {
            size = 0
            hashSlots.fill(-1)
        }

        fun offer(node: Int, lastKey: Int, cost: Float, repeatCount: Int, emittedKeys: Int) {
            val packedKey = (node shl 7) or ((lastKey + 1) and 0x7F)
            var mask = hashSlots.size - 1
            var h = ((packedKey * -0x61c88647) ushr 1) and mask
            while (true) {
                val idx = hashSlots[h]
                if (idx < 0) break
                if (nodes[idx] == node && lastKeys[idx] == lastKey) {
                    if (cost < costs[idx]) {
                        costs[idx] = cost
                        repeats[idx] = repeatCount
                        emitted[idx] = emittedKeys
                    }
                    return
                }
                h = (h + 1) and mask
            }
            if (size == nodes.size) {
                val nextCap = size * 2
                nodes = nodes.copyOf(nextCap)
                lastKeys = lastKeys.copyOf(nextCap)
                costs = costs.copyOf(nextCap)
                repeats = repeats.copyOf(nextCap)
                emitted = emitted.copyOf(nextCap)
            }
            val idx = size++
            nodes[idx] = node
            lastKeys[idx] = lastKey
            costs[idx] = cost
            repeats[idx] = repeatCount
            emitted[idx] = emittedKeys
            if (size * 2 >= hashSlots.size) {
                hashSlots = IntArray(hashSlots.size * 2) { -1 }
                mask = hashSlots.size - 1
                for (i in 0 until size) {
                    val pk = (nodes[i] shl 7) or ((lastKeys[i] + 1) and 0x7F)
                    var slot = ((pk * -0x61c88647) ushr 1) and mask
                    while (hashSlots[slot] >= 0) slot = (slot + 1) and mask
                    hashSlots[slot] = i
                }
            } else {
                hashSlots[h] = idx
            }
        }

        fun topIndices(maxKeep: Int): IntArray {
            if (size <= maxKeep) return IntArray(size) { it }
            val order = Array(size) { it }
            order.sortBy { costs[it] }
            return IntArray(maxKeep) { order[it] }
        }
    }

    private fun decodeLexiconSlots(
        profile: LayoutProfile,
        trajectory: AnalyzedTrajectory,
        slots: List<GlideAnchorSlot>,
        trie: LexiconCsrTrie,
        enableTargetKeyCorrection: Boolean,
        enableSameKeyRepeat: Boolean,
        relaxed: Boolean,
        beamWidth: Int,
        limit: Int,
    ): List<ProbabilisticCandidate> {
        val weights = profile.baseWeights.modulateForTrajectory(trajectory.trajectoryQuality, hasContext = false)
        // 按布局歧义度与轨迹质量自适应校准各概率分量系数
        val posScale = if (relaxed) 0.45f else (0.62f + 0.32f * (weights.keyPosition + weights.kinematicsAndTurn))
        val skipScale = if (!enableTargetKeyCorrection) 1.35f else if (relaxed) 0.68f else 0.95f
        val priorWeight = 0.22f + 0.42f * weights.languageAndContext
        val maxSameKeyExtra = when {
            !enableSameKeyRepeat -> 0
            profile.ambiguityEntropyBits >= 1.15f -> 2 // 九键支持单槽最多连出 3 个同键字母（如 744 shi、6222）
            profile.hasMultiLetterKeys -> 2            // 14/17/18 键支持合并键内连续双/三字母（如 shui 的 ui、er）
            else -> 1                                  // 26 键支持双写字母（如 hello、book、xianni）
        }

        var current = BeamTable(beamWidth * 2)
        var next = BeamTable(beamWidth * 4)
        current.offer(node = 0, lastKey = -1, cost = 0f, repeatCount = 0, emittedKeys = 0)

        for (sIdx in slots.indices) {
            val slot = slots[sIdx]
            next.clear()
            val activeIndices = current.topIndices(beamWidth)

            // 计算跳过当前槽位的代价
            val rawAct = if (enableTargetKeyCorrection) slot.slotActivationProb else 0.65f
            val skipCost = when {
                slot.isStart && slot.isEnd -> 4.5f
                slot.isStart -> if (relaxed || trajectory.trajectoryQuality < 0.48f) 1.05f else 1.95f
                slot.isEnd -> if (relaxed || trajectory.trajectoryQuality < 0.52f) 1.00f else 1.75f
                else -> (-ln((1f - rawAct.coerceIn(0.01f, 0.94f)).toDouble()).toFloat()) * skipScale
            }

            val hyps = if (relaxed) slot.hypotheses else slot.hypotheses.take(4)

            for (ai in activeIndices) {
                val baseNode = current.nodes[ai]
                val prevKey = current.lastKeys[ai]
                val baseCost = current.costs[ai]
                val baseRepeats = current.repeats[ai]
                val baseEmitted = current.emitted[ai]

                // 分支 1：跳过当前槽位（途经键、起手微钩或末尾冲出键）
                if (!slot.isEnd || baseEmitted >= 1) {
                    next.offer(baseNode, prevKey, baseCost + skipCost, baseRepeats, baseEmitted)
                }

                // 分支 2：消费当前槽位的候选物理键 h
                for (hi in hyps.indices) {
                    val h = hyps[hi]
                    val kIdx = h.keyIndex
                    val aKey = profile.keys[kIdx]
                    val rawKeyCost = if (enableTargetKeyCorrection) {
                        // 生成式对数似然比：轨迹真实压过某键但未转弯（如 women 9->6->3->6 的 6，或 after 的 f）空间距离接近 0，不课以高额漏转惩罚；
                        // 仅施加轻微非锚点奥卡姆代价以抑制无字典依据的途经多余键，而跳过高激活拐点/端点则承受高额 skipCost。
                        val distCost = (0.48f * h.anisotropicDist * h.anisotropicDist +
                            0.38f * max(0f, h.anisotropicDist - 0.52f)) * posScale
                        val nonAnchorOccam = (1f - h.targetProb.coerceIn(0f, 1f)) * 0.19f
                        distCost + nonAnchorOccam
                    } else {
                        // 关闭目标键概率纠错（消融对照）时仅按中心距离计代价
                        h.anisotropicDist * 1.15f
                    }
                    val stepKeyCost = if (kIdx == prevKey) {
                        min(rawKeyCost, sameKeyStepCost(profile, aKey, h.dwellEvidence, weights.sameKeyRepeat))
                    } else rawKeyCost

                    // 2a. 直接在当前前缀树节点展开物理键 kIdx 上的合法字符（词表词全词先验已在 wordPrior 中，不按字母长度重复累加惩罚）
                    expandKeyOnTrie(
                        profile = profile,
                        trie = trie,
                        fromNode = baseNode,
                        aKey = aKey,
                        dwellEvidence = h.dwellEvidence,
                        entryCost = baseCost + stepKeyCost,
                        charCondScale = 0f,
                        repeatWeight = weights.sameKeyRepeat,
                        maxExtraSameKey = maxSameKeyExtra,
                        baseRepeats = baseRepeats + (if (kIdx == prevKey) 1 else 0),
                        baseEmitted = baseEmitted + 1,
                        slot = slot,
                        hyps = hyps,
                        primaryHypIndex = hi,
                        enableTargetKeyCorrection = enableTargetKeyCorrection,
                        out = next,
                    )

                    // 2b. 抹平拐角/漏键桥接：当上一命中键与当前键相隔超过一个邻键距时，允许桥接中间擦过的一个邻键
                    if (enableTargetKeyCorrection && prevKey >= 0 && prevKey != kIdx && baseNode != 0) {
                        val directEdge = profile.keys[prevKey].neighbors.firstOrNull { it.keyIndex == kIdx }
                        if (directEdge == null || directEdge.anisotropicDist > 1.28f) {
                            for (nb in profile.keys[prevKey].neighbors) {
                                val midK = nb.keyIndex
                                if (midK == kIdx || midK == prevKey) continue
                                val midPeak = trajectory.peakKeyTargetProb[midK]
                                val nearCur = profile.keys[midK].neighbors.any { it.keyIndex == kIdx }
                                if (!nearCur && midPeak < 0.14f) continue
                                val bridgePenalty = (if (relaxed) 0.72f else 0.96f) - 0.42f * midPeak
                                val midKey = profile.keys[midK]
                                for (mc in midKey.codes) {
                                    val midNode = trie.findChild(baseNode, mc)
                                    if (midNode < 0) continue
                                    expandKeyOnTrie(
                                        profile = profile,
                                        trie = trie,
                                        fromNode = midNode,
                                        aKey = aKey,
                                        dwellEvidence = h.dwellEvidence,
                                        entryCost = baseCost + bridgePenalty + stepKeyCost,
                                        charCondScale = 0f,
                                        repeatWeight = weights.sameKeyRepeat,
                                        maxExtraSameKey = min(1, maxSameKeyExtra),
                                        baseRepeats = baseRepeats,
                                        baseEmitted = baseEmitted + 2,
                                        slot = slot,
                                        hyps = hyps,
                                        primaryHypIndex = hi,
                                        enableTargetKeyCorrection = true,
                                        out = next,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val swap = current
            current = next
            next = swap
        }

        // 汇总到达完整词尾的候选，按（归一化轨迹声学代价 + 动态权重词频先验）排序
        val candidates = ArrayList<ProbabilisticCandidate>(limit * 2)
        val bestByWord = HashMap<String, ProbabilisticCandidate>(current.size)
        val normDivisor = max(2f, slots.count { it.slotActivationProb >= 0.45f }.toFloat())

        for (i in 0 until current.size) {
            val node = current.nodes[i]
            if (node <= 0 || !trie.isWordEnd(node)) continue
            val word = trie.spell(node)
            val acoustic = (current.costs[i] / normDivisor).coerceAtLeast(0.005f)
            val prior = trie.wordPrior[node]
            // 单次自然同键连按（如 nihao、xihuan、shui、hello、good）零额外惩罚，仅对 >=3 次长串重复做温和正则化
            val extraRepeatPenalty = max(0, current.repeats[i] - 2) * 0.025f
            val total = acoustic + prior * priorWeight + extraRepeatPenalty
            val cand = ProbabilisticCandidate(
                word = word,
                totalCost = total,
                acousticCost = acoustic,
                priorNorm = prior,
                repeatCount = current.repeats[i],
                listed = true,
            )
            val prev = bestByWord[word]
            if (prev == null || cand.totalCost < prev.totalCost) {
                bestByWord[word] = cand
            }
        }
        candidates.addAll(bestByWord.values)
        candidates.sortWith(compareBy<ProbabilisticCandidate> { it.totalCost }.thenBy { it.word })
        return candidates.take(limit)
    }

    private fun expandKeyOnTrie(
        profile: LayoutProfile,
        trie: LexiconCsrTrie,
        fromNode: Int,
        aKey: AnalyzedKey,
        dwellEvidence: Float,
        entryCost: Float,
        charCondScale: Float,
        repeatWeight: Float,
        maxExtraSameKey: Int,
        baseRepeats: Int,
        baseEmitted: Int,
        slot: GlideAnchorSlot,
        hyps: List<KeyTargetHypothesis>,
        primaryHypIndex: Int,
        enableTargetKeyCorrection: Boolean,
        out: BeamTable,
    ) {
        val codes = aKey.codes
        val isMulti = aKey.isMultiLetter
        val repStep = sameKeyStepCost(profile, aKey, dwellEvidence, repeatWeight)

        for (ci in codes.indices) {
            val c1 = codes[ci]
            val n1 = trie.findChild(fromNode, c1)
            if (n1 < 0) continue
            val c1Cond = if (!isMulti) 0f else {
                -charCondScale * ln(aKey.charGivenKeyProbs[ci].coerceAtLeast(0.02f).toDouble()).toFloat()
            }
            val cost1 = entryCost + c1Cond
            out.offer(n1, aKey.index, cost1, baseRepeats, baseEmitted)

            // 同槽拐角第二邻键竞争（允许用户在拐角处确实连续划过两个相邻按键，如 san 的 s->a）
            if (enableTargetKeyCorrection && hyps.size > 1) {
                for (hj in hyps.indices) {
                    if (hj == primaryHypIndex) continue
                    val h2 = hyps[hj]
                    if (h2.targetProb < 0.11f) continue
                    val k2 = profile.keys[h2.keyIndex]
                    val secondCost = cost1 + slot.multiEmitCost +
                        0.50f * (-ln(h2.targetProb.coerceAtLeast(0.02f).toDouble()).toFloat())
                    for (cj in k2.codes.indices) {
                        val nAdj = trie.findChild(n1, k2.codes[cj])
                        if (nAdj >= 0) {
                            out.offer(nAdj, k2.index, secondCost, baseRepeats, baseEmitted + 1)
                        }
                    }
                }
            }

            // 零位移同键连续字母推断（第 2、第 3 个同键字符）：不强制要求停顿，减速仅降低 repStep
            if (maxExtraSameKey >= 1) {
                for (c2i in codes.indices) {
                    val c2 = codes[c2i]
                    val n2 = trie.findChild(n1, c2)
                    if (n2 < 0) continue
                    val c2Cond = if (!isMulti) 0f else {
                        -charCondScale * 0.7f * ln(aKey.charGivenKeyProbs[c2i].coerceAtLeast(0.02f).toDouble()).toFloat()
                    }
                    val cost2 = cost1 + repStep + c2Cond
                    out.offer(n2, aKey.index, cost2, baseRepeats + 1, baseEmitted)

                    if (maxExtraSameKey >= 2) {
                        for (c3i in codes.indices) {
                            val c3 = codes[c3i]
                            val n3 = trie.findChild(n2, c3)
                            if (n3 < 0) continue
                            val cost3 = cost2 + repStep * 1.15f
                            out.offer(n3, aKey.index, cost3, baseRepeats + 2, baseEmitted)
                        }
                    }
                }
            }
        }
    }

    /**
     * 计算物理键 [aKey] 上的零位移连续重复步进代价：
     * - 多字母键（九键 2..9、14/17/18 键合并键）按键内连续转移概率 R(k) 自动放宽；
     * - 局部减速 [dwellEvidence] > 0 时作为额外正证据扣减代价；无减速（=0）保持常态低门槛，绝不逼迫用户停顿。
     */
    private fun sameKeyStepCost(
        profile: LayoutProfile,
        aKey: AnalyzedKey,
        dwellEvidence: Float,
        repeatWeight: Float,
    ): Float {
        // 严格保持非负步进代价（>= 0.015f），严防末端自然减速产生负代价诱发 666/888 重复膨胀；
        // 无停顿时维持低门槛（~0.04f），局部减速时降至 ~0.015f 作为额外正证据。
        val dwellDiscount = 0.032f * max(0f, dwellEvidence)
        return if (aKey.isMultiLetter) {
            val r = aKey.intraKeyRepeatProb.coerceIn(0.03f, 0.55f)
            val base = (0.052f - 0.045f * r - 0.035f * repeatWeight.coerceIn(0.04f, 0.25f)).coerceIn(0.025f, 0.055f)
            (base - dwellDiscount).coerceIn(0.015f, 0.055f)
        } else {
            // 单字母键双写（hello、good、xianni）
            (0.045f - dwellDiscount).coerceIn(0.018f, 0.050f)
        }
    }

    /** 可循环音节前缀树搜索：支持中文多词/词表外连划在任意合法音节尾回根续拼。 */
    private fun decodeLoopableSyllableSlots(
        profile: LayoutProfile,
        trajectory: AnalyzedTrajectory,
        slots: List<GlideAnchorSlot>,
        syllableTrie: LexiconCsrTrie,
        enableTargetKeyCorrection: Boolean,
        enableSameKeyRepeat: Boolean,
        relaxed: Boolean,
        limit: Int,
    ): List<ProbabilisticCandidate> {
        data class OovState(
            val prefix: String,
            val node: Int,
            val lastKey: Int,
            val cost: Float,
            val syllables: Int,
        )

        val normDivisor = max(2f, slots.count { it.slotActivationProb >= 0.45f }.toFloat())
        val posScale = if (relaxed) 0.45f else 0.68f
        val skipScale = if (!enableTargetKeyCorrection) 1.25f else if (relaxed) 0.55f else 0.75f
        val syllableJumpCost = 0.42f + 0.18f * profile.normalizedAmbiguity
        val maxExtra = if (!enableSameKeyRepeat) 0 else if (profile.hasMultiLetterKeys) 2 else 1

        var beam = ArrayList<OovState>(OOV_BEAM_WIDTH)
        beam += OovState("", 0, -1, 0f, 0)
        val nextMap = HashMap<String, OovState>(OOV_BEAM_WIDTH * 4)

        fun offer(prefix: String, node: Int, lastKey: Int, cost: Float, syls: Int) {
            if (prefix.length + 6 > GlideDecoder.MAX_SENTENCE_KEYS) return
            val stateKey = "$prefix#$node"
            val prev = nextMap[stateKey]
            if (prev == null || cost < prev.cost) {
                nextMap[stateKey] = OovState(prefix, node, lastKey, cost, syls)
            }
        }

        fun stepChar(
            prefix: String,
            fromNode: Int,
            ch: Char,
            keyIdx: Int,
            cost: Float,
            syls: Int,
        ): List<Pair<String, Int>> {
            val out = ArrayList<Pair<String, Int>>(2)
            val direct = syllableTrie.findChild(fromNode, ch)
            if (direct >= 0) {
                offer(prefix, direct, keyIdx, cost, syls)
                out += prefix to direct
            }
            if (fromNode > 0 && syllableTrie.isWordEnd(fromNode)) {
                val completed = prefix + syllableTrie.spell(fromNode)
                val restarted = syllableTrie.findChild(0, ch)
                if (restarted >= 0) {
                    val jumpCost = cost + syllableJumpCost + syllableTrie.wordPrior[fromNode] * 0.25f
                    offer(completed, restarted, keyIdx, jumpCost, syls + 1)
                    out += completed to restarted
                }
            }
            return out
        }

        for (slot in slots) {
            nextMap.clear()
            val rawAct = if (enableTargetKeyCorrection) slot.slotActivationProb else 0.65f
            val skipCost = when {
                slot.isStart && slot.isEnd -> 4.5f
                slot.isStart || slot.isEnd -> if (relaxed) 1.0f else 1.7f
                else -> (-ln((1f - rawAct.coerceIn(0.01f, 0.94f)).toDouble()).toFloat()) * skipScale
            }
            val hyps = slot.hypotheses.take(3)
            for (st in beam) {
                if (!slot.isEnd || st.node > 0 || st.prefix.isNotEmpty()) {
                    offer(st.prefix, st.node, st.lastKey, st.cost + skipCost, st.syllables)
                }
                for (h in hyps) {
                    val aKey = profile.keys[h.keyIndex]
                    val emitCost = (0.48f * h.anisotropicDist * h.anisotropicDist +
                        0.38f * max(0f, h.anisotropicDist - 0.52f)) * posScale +
                        (1f - h.targetProb.coerceIn(0f, 1f)) * 0.19f
                    val repCost = sameKeyStepCost(profile, aKey, h.dwellEvidence, profile.baseWeights.sameKeyRepeat).coerceAtLeast(0f)
                    for (c1 in aKey.codes) {
                        val reached1 = stepChar(st.prefix, st.node, c1, aKey.index, st.cost + emitCost, st.syllables)
                        if (maxExtra >= 1 && reached1.isNotEmpty()) {
                            for ((p1, n1) in reached1) {
                                for (c2 in aKey.codes) {
                                    stepChar(p1, n1, c2, aKey.index, st.cost + emitCost + repCost, st.syllables)
                                }
                            }
                        }
                    }
                }
            }
            val sorted = nextMap.values.sortedBy { it.cost }
            beam = ArrayList(min(OOV_BEAM_WIDTH, sorted.size))
            for (i in 0 until min(OOV_BEAM_WIDTH, sorted.size)) beam += sorted[i]
        }

        val finals = HashMap<String, ProbabilisticCandidate>()
        for (st in beam) {
            if (st.node <= 0 || !syllableTrie.isWordEnd(st.node)) continue
            val full = st.prefix + syllableTrie.spell(st.node)
            if (full.isEmpty() || full.length > GlideDecoder.MAX_SENTENCE_KEYS) continue
            val acoustic = (st.cost + syllableTrie.wordPrior[st.node] * 0.25f) / normDivisor
            val unlistedPrior = 1.65f
            val total = acoustic + unlistedPrior * 0.65f
            val cand = ProbabilisticCandidate(
                word = full,
                totalCost = total,
                acousticCost = acoustic,
                priorNorm = unlistedPrior,
                repeatCount = 0,
                listed = false,
            )
            val prev = finals[full]
            if (prev == null || cand.totalCost < prev.totalCost) finals[full] = cand
        }
        return finals.values.sortedWith(compareBy<ProbabilisticCandidate> { it.totalCost }.thenBy { it.word }).take(limit)
    }
}
