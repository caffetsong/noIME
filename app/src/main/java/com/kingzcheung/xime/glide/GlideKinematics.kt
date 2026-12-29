package com.kingzcheung.xime.glide

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 单个物理按键在某个轨迹局部槽位上的目标假设。 */
data class KeyTargetHypothesis(
    val keyIndex: Int,
    /** P(目标键 | 距离, 速度, 加速度, 曲率, 停留时间, 方向变化)。 */
    val targetProb: Float,
    /** 轨迹在该槽位离该按键中心的各向异性距离。 */
    val anisotropicDist: Float,
    /** 局部减速/停留证据 [-0.5, 1.0]；无时间戳或匀速滑行时为 0。 */
    val dwellEvidence: Float,
    /** 局部转向角（弧度，[0, PI]）。 */
    val turnAngleRad: Float,
)

/**
 * 轨迹上的一个候选目标槽位（起点、拐角竞争簇、减速点、途经键或终点）。
 * - 拐角附近的多个相邻物理键进入同一个 [GlideAnchorSlot] 竞争主位置，抑制单次拐弯爆出多个多余字母；
 * - 同时保留 [multiEmitCost] 有限惩罚，允许词典/拼音真正需要连续两个邻键时在束搜索中展开双键路径。
 */
class GlideAnchorSlot(
    val slotIndex: Int,
    val centerFrame: Int,
    val x: Float,
    val y: Float,
    val isStart: Boolean,
    val isEnd: Boolean,
    /** 该位置确实应当产出一个目标编码键的概率。高速直线穿越槽位接近 0.02~0.08，拐点/起止点接近 0.90~0.99。 */
    val slotActivationProb: Float,
    /** 在同一拐角/相邻区域连续产出第二个不同物理键的附加负对数似然代价（允许真邻键连输，抑制拐角多键）。 */
    val multiEmitCost: Float,
    val hypotheses: List<KeyTargetHypothesis>,
)

/** 经过起落手钩尾清理、运动学分析、目标键概率估计与偏手估计后的完整轨迹特征。 */
class AnalyzedTrajectory(
    /** 去除了明显起手钩与抬手甩尾后的有效轨迹 X（过短音节自动保留原貌）。 */
    val cleanedXs: FloatArray,
    val cleanedYs: FloatArray,
    val cleanedTs: LongArray?,
    /** 按局部键距均匀弧长重采样的细粒度运动学帧。 */
    val frameX: FloatArray,
    val frameY: FloatArray,
    /** 扣除分体中缝后的有效轨迹弧长（像素）。 */
    val effectiveArcLength: Float,
    /** 有效弧长折算的键距倍数。 */
    val pathLengthInKeys: Float,
    /** 每一帧相对中位速度的比值（1.0 = 中位速度；无时间戳时全 1.0）。 */
    val relativeSpeed: FloatArray,
    /** 每一帧的归一化切向加速度（负值代表减速进键）。 */
    val tangentialAccel: FloatArray,
    /** 每一帧的多尺度转向角（弧度，[0, PI]，兼顾尖锐折角与被抹平的圆弧拐角）。 */
    val turnAngleRad: FloatArray,
    /** 每一帧的曲率（转向角 / 局部弧长，按 keyUnit 归一化）。 */
    val curvature: FloatArray,
    /** 每一帧的停留/减速证据 [-0.5, 1.0]。 */
    val dwellEvidence: FloatArray,
    /** 按轨迹先后顺序排列的目标键竞争槽位序列。 */
    val slots: List<GlideAnchorSlot>,
    /** 每个物理按键在整条轨迹上的峰值目标键概率（供诊断、测试与候选核验）。 */
    val peakKeyTargetProb: FloatArray,
    /** 估计出的整笔全局偏手位移（像素，已限制在安全容差内）。 */
    val handBiasX: Float,
    val handBiasY: Float,
    /** 轨迹整体几何规范度评分 Q(tau) in [0, 1]（标准滑行高、放飞潦草滑行低，驱动动态融合权重）。 */
    val trajectoryQuality: Float,
    val trimmedHead: Boolean,
    val trimmedTail: Boolean,
) {
    /** 应用全局偏手修正后的轨迹坐标（供二次几何对齐）。 */
    fun biasCorrectedCoords(): Pair<FloatArray, FloatArray> {
        if (abs(handBiasX) < 1e-3f && abs(handBiasY) < 1e-3f) return cleanedXs to cleanedYs
        return FloatArray(cleanedXs.size) { cleanedXs[it] - handBiasX } to
            FloatArray(cleanedYs.size) { cleanedYs[it] - handBiasY }
    }
}

/**
 * 滑行专用运动学与纠错特征提取器：
 * 区分目标按键与高速途经/擦边按键，专门处理拐角冲过头、拐角抹平、单次拐角多键、起手钩、抬手甩尾、整体偏手与超短音节。
 */
object GlideKinematics {
    private const val STEP_KEYS = 0.20f
    private const val MAX_FRAMES = 160
    private const val PI_F = Math.PI.toFloat()

    fun analyze(
        profile: LayoutProfile,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray? = null,
    ): AnalyzedTrajectory {
        val n = min(xs.size, ys.size)
        if (n == 0) {
            return emptyTrajectory(profile)
        }
        val validTs = ts?.takeIf { it.size >= n && isMonotonicValidTime(it, n) }
        val baseX = if (xs.size == n) xs else xs.copyOf(n)
        val baseY = if (ys.size == n) ys else ys.copyOf(n)
        val baseT = validTs?.let { if (it.size == n) it else it.copyOf(n) }

        // 1. 起手小钩与抬手甩尾自适应检测与裁剪（保护 <=1.6 键宽的超短单音节如 de、ni、si、shi）。
        val trim = trimHooksAndFlicks(profile, baseX, baseY, baseT)
        val cx = trim.xs
        val cy = trim.ys
        val ct = trim.ts

        // 2. 细粒度弧长重采样（保留插值时间），消除采样帧率差异。
        var rawArc = 0f
        var effArc = 0f
        val cumRawArc = FloatArray(cx.size)
        for (i in 1 until cx.size) {
            val dRaw = hypot(cx[i] - cx[i - 1], cy[i] - cy[i - 1])
            val dEff = profile.effectiveDistance(cx[i - 1], cy[i - 1], cx[i], cy[i])
            rawArc += dRaw
            effArc += dEff
            cumRawArc[i] = rawArc
        }
        val minPitch = min(profile.colPitch, profile.rowPitch).coerceAtLeast(1f)
        val pathKeys = effArc / profile.keyUnit.coerceAtLeast(1f)
        if (cx.size < 2 || rawArc < 1e-2f) {
            return singlePointTrajectory(profile, cx, cy, ct)
        }

        val targetStep = max(minPitch * STEP_KEYS, rawArc / (MAX_FRAMES - 1))
        val m = (rawArc / targetStep).toInt().coerceAtLeast(3).coerceAtMost(MAX_FRAMES - 1) + 1
        val fx = FloatArray(m)
        val fy = FloatArray(m)
        val ft = if (ct != null) FloatArray(m) else null
        var cursor = 1
        val t0 = ct?.get(0) ?: 0L
        for (fi in 0 until m) {
            val targetS = if (fi == m - 1) rawArc else (rawArc * fi) / (m - 1)
            while (cursor < cumRawArc.lastIndex && cumRawArc[cursor] < targetS) cursor++
            val s0 = cumRawArc[cursor - 1]
            val s1 = cumRawArc[cursor]
            val frac = if (s1 > s0) ((targetS - s0) / (s1 - s0)).coerceIn(0f, 1f) else 0f
            fx[fi] = cx[cursor - 1] + (cx[cursor] - cx[cursor - 1]) * frac
            fy[fi] = cy[cursor - 1] + (cy[cursor] - cy[cursor - 1]) * frac
            if (ft != null && ct != null) {
                val dt0 = (ct[cursor - 1] - t0).toFloat()
                val dt1 = (ct[cursor] - t0).toFloat()
                ft[fi] = dt0 + (dt1 - dt0) * frac
            }
        }
        val frameStep = rawArc / (m - 1).coerceAtLeast(1)

        // 3. 计算局部速度、切向加速度与停留/减速证据（无时间戳时保持中性 0，绝不强迫用户停顿）。
        val relSpeed = FloatArray(m) { 1f }
        val accel = FloatArray(m)
        val dwell = FloatArray(m)
        if (ft != null && ft.isNotEmpty() && ft[ft.size - 1] > ft[0] + 8f) {
            val rawVel = FloatArray(m)
            for (i in 0 until m) {
                val lo = (i - 1).coerceAtLeast(0)
                val hi = (i + 1).coerceAtMost(m - 1)
                val dt = (ft[hi] - ft[lo]).coerceAtLeast(1f)
                val ds = profile.effectiveDistance(fx[lo], fy[lo], fx[hi], fy[hi])
                rawVel[i] = ds / dt
            }
            val sortedVel = rawVel.copyOf().apply { sort() }
            val medianVel = sortedVel[m / 2].coerceAtLeast(1e-3f)
            for (i in 0 until m) {
                relSpeed[i] = (rawVel[i] / medianVel).coerceIn(0.10f, 4.0f)
            }
            for (i in 1 until m - 1) {
                accel[i] = ((relSpeed[i + 1] - relSpeed[i - 1]) * 0.5f).coerceIn(-2.0f, 2.0f)
            }
            // 与邻域局部峰值速度对比识别真实减速，不要求完全停下。
            val win = max(2, (1.2f * minPitch / frameStep.coerceAtLeast(1f)).toInt())
            for (i in 1 until m - 1) {
                var leftFast = relSpeed[i]
                var rightFast = relSpeed[i]
                for (j in max(0, i - win) until i) leftFast = max(leftFast, relSpeed[j])
                for (j in i + 1..min(m - 1, i + win)) rightFast = max(rightFast, relSpeed[j])
                val surrounding = ((leftFast + rightFast) * 0.5f).coerceAtLeast(0.45f)
                val slowRatio = surrounding / relSpeed[i].coerceAtLeast(0.12f)
                // slowRatio > 1.35 即有明显减速（正证据）；relSpeed > 1.25 且未减速为高速穿越（负证据）。
                dwell[i] = when {
                    slowRatio >= 1.28f -> ((slowRatio - 1.28f) / 1.45f).coerceIn(0f, 1f)
                    relSpeed[i] >= 1.20f -> -((relSpeed[i] - 1.20f) / 1.50f).coerceIn(0f, 0.55f)
                    else -> 0f
                }
            }
        }

        // 4. 多尺度方向变化角与曲率：同时捕获尖锐折角（spanShort）与快速滑行被抹平的圆弧弯（spanWide）。
        val spanShort = max(1, (0.32f * minPitch / frameStep.coerceAtLeast(1f)).toInt())
        val spanWide = max(spanShort + 1, (0.68f * minPitch / frameStep.coerceAtLeast(1f)).toInt())
        val turnRad = FloatArray(m)
        val curv = FloatArray(m)
        for (i in 1 until m - 1) {
            val a1 = localTurnAngle(fx, fy, i, spanShort)
            val a2 = localTurnAngle(fx, fy, i, spanWide)
            // 圆弧抹平拐角在宽跨度下呈显著总转角，取加权包络。
            val combined = max(a1, a2 * 0.86f)
            turnRad[i] = combined
            val chordKeys = (2 * spanShort * frameStep / profile.keyUnit.coerceAtLeast(1f)).coerceAtLeast(0.25f)
            curv[i] = combined / chordKeys
        }

        // 5. 构建目标键竞争槽位序列与每键峰值目标概率。
        val peakProbs = FloatArray(profile.keyCount)
        val slots = buildAnchorSlots(
            profile = profile,
            fx = fx,
            fy = fy,
            frameStep = frameStep,
            relSpeed = relSpeed,
            accel = accel,
            turnRad = turnRad,
            curv = curv,
            dwell = dwell,
            peakOut = peakProbs,
        )

        // 6. 估计全局偏手 (handBiasX, handBiasY) 与整笔轨迹规范度 Q(tau)。
        val (biasX, biasY) = estimateHandBias(profile, slots)
        val quality = estimateTrajectoryQuality(profile, fx, fy, frameStep, turnRad, slots)

        return AnalyzedTrajectory(
            cleanedXs = cx,
            cleanedYs = cy,
            cleanedTs = ct,
            frameX = fx,
            frameY = fy,
            effectiveArcLength = effArc,
            pathLengthInKeys = pathKeys,
            relativeSpeed = relSpeed,
            tangentialAccel = accel,
            turnAngleRad = turnRad,
            curvature = curv,
            dwellEvidence = dwell,
            slots = slots,
            peakKeyTargetProb = peakProbs,
            handBiasX = biasX,
            handBiasY = biasY,
            trajectoryQuality = quality,
            trimmedHead = trim.trimmedHead,
            trimmedTail = trim.trimmedTail,
        )
    }

    private class TrimResult(
        val xs: FloatArray,
        val ys: FloatArray,
        val ts: LongArray?,
        val trimmedHead: Boolean,
        val trimmedTail: Boolean,
    )

    /**
     * 起落手伪影检测：
     * - 起手钩：落指瞬间手指肚滚动造成 < 0.65 键宽的反向折钩（与后续主运动方向夹角 > 95 度）；
     * - 抬手甩尾：松手瞬间末段（< 1.4 键宽）速度骤增（> 1.85 倍中位速度）并冲出前一个减速/转向键。
     */
    private fun trimHooksAndFlicks(
        profile: LayoutProfile,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray?,
    ): TrimResult {
        val n = xs.size
        if (n < 5) return TrimResult(xs, ys, ts, false, false)
        val unit = profile.keyUnit.coerceAtLeast(1f)
        var totalLen = 0f
        val segLen = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            val d = hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
            segLen[i] = d
            totalLen += d
        }
        // 短音节轨迹（< 1.85 键宽）整段都是有效行程，不裁剪以免误伤超短音节。
        if (totalLen < 1.85f * unit) return TrimResult(xs, ys, ts, false, false)

        var startIdx = 0
        var endIdx = n - 1

        // 检测起手反向小钩（在 0.12..0.58 键宽内立刻发生 > 100 度折返）。
        var walkedHead = 0f
        for (i in 1 until min(n - 2, 12)) {
            walkedHead += segLen[i - 1]
            if (walkedHead < 0.10f * unit) continue
            if (walkedHead > 0.58f * unit) break
            // 找后续约 0.8 键宽处的主方向参照点。
            var ref = i + 1
            var forward = 0f
            while (ref < n - 1 && forward < 0.75f * unit) {
                forward += segLen[ref - 1]
                ref++
            }
            if (forward < 0.40f * unit) break
            val hookDx = xs[i] - xs[0]
            val hookDy = ys[i] - ys[0]
            val mainDx = xs[ref] - xs[i]
            val mainDy = ys[ref] - ys[i]
            val angle = vectorAngle(hookDx, hookDy, mainDx, mainDy)
            // 起手钩需在同一物理键或紧邻边缘内突然反向，不能把真正的双字母短起手折返误裁掉。
            val k0 = profile.nearestKeyAt(xs[0], ys[0], 1.2f)
            val ki = profile.nearestKeyAt(xs[i], ys[i], 1.2f)
            if (angle > 1.83f && (k0 == ki || walkedHead < 0.32f * unit)) { // > ~105 deg
                startIdx = i
                break
            }
        }

        // 检测抬手高速甩尾（仅在具备可靠时间戳且末段出现速度突刺 + 方向偏折时自动截断）。
        if (ts != null && ts[endIdx] > ts[startIdx] + 35L) {
            val vels = ArrayList<Float>(endIdx - startIdx)
            for (i in startIdx until endIdx) {
                val dt = (ts[i + 1] - ts[i]).coerceAtLeast(1L).toFloat()
                if (segLen[i] > 0.5f) vels += segLen[i] / dt
            }
            if (vels.size >= 5) {
                val sorted = vels.sorted()
                val medV = sorted[sorted.size / 2].coerceAtLeast(1e-3f)
                var walkedTail = 0f
                var candidateCut = -1
                for (i in endIdx - 1 downTo max(startIdx + 2, endIdx - 10)) {
                    walkedTail += segLen[i]
                    if (walkedTail > 1.35f * unit) break
                    val dt = (ts[endIdx] - ts[i]).coerceAtLeast(1L).toFloat()
                    val tailVel = walkedTail / dt
                    // 检查 i 处之前是否有明显减速或稳定方向，而 i..end 突然加速甩出另一按键。
                    val prevSpanStart = (i - 3).coerceAtLeast(startIdx)
                    val prevDt = (ts[i] - ts[prevSpanStart]).coerceAtLeast(1L).toFloat()
                    var prevDist = 0f
                    for (k in prevSpanStart until i) prevDist += segLen[k]
                    val prevVel = prevDist / prevDt
                    val flickAngle = vectorAngle(
                        xs[i] - xs[prevSpanStart],
                        ys[i] - ys[prevSpanStart],
                        xs[endIdx] - xs[i],
                        ys[endIdx] - ys[i],
                    )
                    val ki = profile.nearestKeyAt(xs[i], ys[i], 0.95f)
                    val kEnd = profile.nearestKeyAt(xs[endIdx], ys[endIdx], 0.95f)
                    if (ki >= 0 && ki != kEnd &&
                        tailVel > medV * 2.05f &&
                        tailVel > prevVel * 1.95f &&
                        (flickAngle > 0.78f || prevVel < medV * 0.72f) &&
                        totalLen - walkedTail >= 1.15f * unit
                    ) {
                        candidateCut = i
                    }
                }
                if (candidateCut > startIdx + 1) {
                    endIdx = candidateCut
                }
            }
        }

        if (startIdx == 0 && endIdx == n - 1) {
            return TrimResult(xs, ys, ts, false, false)
        }
        val outLen = endIdx - startIdx + 1
        return TrimResult(
            xs = xs.copyOfRange(startIdx, endIdx + 1),
            ys = ys.copyOfRange(startIdx, endIdx + 1),
            ts = ts?.copyOfRange(startIdx, endIdx + 1),
            trimmedHead = startIdx > 0,
            trimmedTail = endIdx < n - 1 && outLen >= 2,
        )
    }

    private fun buildAnchorSlots(
        profile: LayoutProfile,
        fx: FloatArray,
        fy: FloatArray,
        frameStep: Float,
        relSpeed: FloatArray,
        accel: FloatArray,
        turnRad: FloatArray,
        curv: FloatArray,
        dwell: FloatArray,
        peakOut: FloatArray,
    ): List<GlideAnchorSlot> {
        val m = fx.size
        val minPitch = min(profile.colPitch, profile.rowPitch).coerceAtLeast(1f)

        // 第一步：提取轨迹锚点事件帧：
        // 1) 起点帧 0；2) 局部转向角峰值帧与明显减速峰值帧；3) 物理按键穿越区间的最近中心帧；4) 终点帧 m-1。
        val turnRadiusFrames = max(2, (0.58f * minPitch / frameStep.coerceAtLeast(1f)).toInt())
        val isTurnPeak = BooleanArray(m)
        for (i in 1 until m - 1) {
            val angle = turnRad[i]
            if (angle < 0.30f) continue // ~17.2 deg 以下视为直线微抖
            var localMax = true
            val lo = max(1, i - turnRadiusFrames)
            val hi = min(m - 2, i + turnRadiusFrames)
            for (j in lo..hi) {
                if (turnRad[j] > angle + 1e-4f) {
                    localMax = false
                    break
                }
            }
            if (localMax) isTurnPeak[i] = true
        }

        // 记录轨迹顺序造访的物理按键区间 [enter..exit] 及离键中心最近帧 bestFrame。
        class RawVisit(
            val keyIndex: Int,
            val enterFrame: Int,
            var exitFrame: Int,
            var bestFrame: Int,
            var bestDist: Float,
            var maxTurnInVisit: Float,
            var maxDwellInVisit: Float,
            var minAccelInVisit: Float,
        )

        val visits = ArrayList<RawVisit>()
        var currentKey = -1
        for (i in 0 until m) {
            val k = profile.nearestKeyAt(fx[i], fy[i], maxNormalizedDist = 0.92f)
            if (k < 0) {
                currentKey = -1
                continue
            }
            val d = profile.keys[k].centerAnisotropicDistance(fx[i], fy[i], profile.colPitch, profile.rowPitch)
            val prevVisit = visits.lastOrNull()
            if (k == currentKey && prevVisit != null) {
                prevVisit.exitFrame = i
                if (d < prevVisit.bestDist) {
                    prevVisit.bestDist = d
                    prevVisit.bestFrame = i
                }
                prevVisit.maxTurnInVisit = max(prevVisit.maxTurnInVisit, turnRad[i])
                prevVisit.maxDwellInVisit = max(prevVisit.maxDwellInVisit, dwell[i])
                prevVisit.minAccelInVisit = min(prevVisit.minAccelInVisit, accel[i])
            } else {
                visits += RawVisit(
                    keyIndex = k,
                    enterFrame = i,
                    exitFrame = i,
                    bestFrame = i,
                    bestDist = d,
                    maxTurnInVisit = turnRad[i],
                    maxDwellInVisit = dwell[i],
                    minAccelInVisit = accel[i],
                )
                currentKey = k
            }
        }

        // 确保被圆弧抹平、擦过键缝的真实拐角峰值帧即使没落在某个键正中心，也会生成竞争事件！
        data class CandidateEvent(
            val frame: Int,
            val primaryKey: Int,
            val isStart: Boolean,
            val isEnd: Boolean,
            val turnAngle: Float,
            val dwellScore: Float,
            val decelScore: Float,
        )

        val rawEvents = ArrayList<CandidateEvent>()
        // 起点事件
        rawEvents += CandidateEvent(
            frame = 0,
            primaryKey = profile.nearestKeyAt(fx[0], fy[0], 1.45f),
            isStart = true,
            isEnd = false,
            turnAngle = turnRad[0],
            dwellScore = dwell[0],
            decelScore = 0f,
        )
        // 中间按键访问事件
        for (v in visits) {
            if (v.enterFrame == 0 && v.exitFrame <= turnRadiusFrames) continue
            if (v.exitFrame == m - 1 && v.enterFrame >= m - 1 - turnRadiusFrames) continue
            rawEvents += CandidateEvent(
                frame = v.bestFrame,
                primaryKey = v.keyIndex,
                isStart = false,
                isEnd = false,
                turnAngle = v.maxTurnInVisit,
                dwellScore = v.maxDwellInVisit,
                decelScore = (-v.minAccelInVisit).coerceAtLeast(0f),
            )
        }
        // 补充未命中键中心的显著拐点峰值（例如圆弧抹平拐角从两个键缝中间掠过）
        for (i in 1 until m - 1) {
            if (!isTurnPeak[i]) continue
            val covered = rawEvents.any { abs(it.frame - i) <= turnRadiusFrames }
            if (!covered) {
                rawEvents += CandidateEvent(
                    frame = i,
                    primaryKey = profile.nearestKeyAt(fx[i], fy[i], 1.45f),
                    isStart = false,
                    isEnd = false,
                    turnAngle = turnRad[i],
                    dwellScore = dwell[i],
                    decelScore = (-accel[i]).coerceAtLeast(0f),
                )
            }
        }
        // 终点事件
        rawEvents += CandidateEvent(
            frame = m - 1,
            primaryKey = profile.nearestKeyAt(fx[m - 1], fy[m - 1], 1.45f),
            isStart = false,
            isEnd = true,
            turnAngle = turnRad[m - 1],
            dwellScore = dwell[m - 1],
            decelScore = (-accel[m - 1]).coerceAtLeast(0f),
        )

        val sortedEvents = rawEvents.sortedWith(
            compareBy<CandidateEvent> { if (it.isStart) -1 else if (it.isEnd) m + 1 else it.frame }
        )

        // 第二步：拐角邻域聚类（Turn-Slot Neighborhood Competition）：
        // 紧邻一个显著转向峰（turnAngle >= 42°）前后的擦边访问（如拐进 A 前擦到 S、拐出 A 后擦到 W）合并进同一个竞争槽位，
        // 避免一次转向被拆成 S->A->W 三个必选字母，同时保留它们作为槽位内的候选假设！
        val mergedClusters = ArrayList<MutableList<CandidateEvent>>()
        for (ev in sortedEvents) {
            if (ev.isStart || ev.isEnd || mergedClusters.isEmpty()) {
                mergedClusters += mutableListOf(ev)
                continue
            }
            val prevCluster = mergedClusters.lastOrNull()
            val prevAnchor = prevCluster?.maxByOrNull { it.turnAngle } ?: prevCluster?.lastOrNull()
            if (prevCluster != null && prevAnchor != null && !prevAnchor.isStart) {
                val frameGap = ev.frame - prevAnchor.frame
                val arcGapPitch = frameGap * frameStep / minPitch
                val eitherIsTurn = max(prevAnchor.turnAngle, ev.turnAngle) >= 0.72f // >= ~41 deg
                val keysAdjacent = prevAnchor.primaryKey >= 0 && ev.primaryKey >= 0 &&
                    (prevAnchor.primaryKey == ev.primaryKey ||
                        profile.keys[prevAnchor.primaryKey].neighbors.any { it.keyIndex == ev.primaryKey && it.anisotropicDist <= 1.28f })
                // 若处于同一次转向邻域（间距 <= 1.15 局部键距且物理相邻），归入同一竞争槽位。
                if (eitherIsTurn && keysAdjacent && arcGapPitch <= 1.15f) {
                    prevCluster += ev
                    continue
                }
            }
            mergedClusters += mutableListOf(ev)
        }

        // 若首/尾紧挨着擦过起手/落手邻键（< 0.55 键宽且无转向），并入起止槽位竞争。
        if (mergedClusters.size >= 3) {
            val first = mergedClusters[0]
            val second = mergedClusters[1]
            val secEv = second.firstOrNull()
            if (secEv != null && !secEv.isEnd && secEv.turnAngle < 0.55f &&
                secEv.frame * frameStep / profile.keyUnit.coerceAtLeast(1f) < 0.52f
            ) {
                first.addAll(second)
                mergedClusters.removeAt(1)
            }
        }
        if (mergedClusters.size >= 3) {
            val last = mergedClusters[mergedClusters.size - 1]
            val beforeLast = mergedClusters[mergedClusters.size - 2]
            val befEv = beforeLast.lastOrNull()
            if (befEv != null && !befEv.isStart && befEv.turnAngle < 0.55f &&
                (m - 1 - befEv.frame) * frameStep / profile.keyUnit.coerceAtLeast(1f) < 0.52f
            ) {
                beforeLast.addAll(last)
                mergedClusters.removeAt(mergedClusters.lastIndex)
            }
        }

        // 第三步：对每个聚类槽位计算目标键概率 P(target key | dist, v, a, curvature, dwell, turnAngle)。
        val slots = ArrayList<GlideAnchorSlot>(mergedClusters.size)
        for ((slotIdx, cluster) in mergedClusters.withIndex()) {
            val isStart = cluster.any { it.isStart }
            val isEnd = cluster.any { it.isEnd }
            val repEvent = when {
                isStart -> cluster.first { it.isStart }
                isEnd -> cluster.last { it.isEnd }
                else -> cluster.maxByOrNull { it.turnAngle * 1.4f + max(0f, it.dwellScore) * 0.8f } ?: cluster[cluster.size / 2]
            }
            val cf = repEvent.frame
            val sx = fx[cf]
            val sy = fy[cf]

            // 收集该槽位附近所有有资格参与竞争的物理键（簇内命中的键 + 距锚点 <= 1.38 键距的邻键）。
            val candidateKeys = LinkedHashSet<Int>()
            for (ev in cluster) if (ev.primaryKey >= 0) candidateKeys += ev.primaryKey
            for (k in profile.keys) {
                val d = k.centerAnisotropicDistance(sx, sy, profile.colPitch, profile.rowPitch)
                if (d <= 1.38f) candidateKeys += k.index
            }
            if (candidateKeys.isEmpty()) {
                val fallback = profile.nearestKeyAt(sx, sy, 2.2f)
                if (fallback >= 0) candidateKeys += fallback
            }

            val clusterMaxTurn = cluster.maxOf { it.turnAngle }
            val clusterMaxDwell = cluster.maxOf { it.dwellScore }
            val hypotheses = ArrayList<KeyTargetHypothesis>(candidateKeys.size)

            for (kIdx in candidateKeys) {
                val key = profile.keys[kIdx]
                // 在簇覆盖的帧窗口内找该按键的最佳几何与运动学对齐点。
                val winLo = (cluster.minOf { it.frame } - turnRadiusFrames / 2).coerceAtLeast(0)
                val winHi = (cluster.maxOf { it.frame } + turnRadiusFrames / 2).coerceAtMost(m - 1)
                var bestAniso = Float.POSITIVE_INFINITY
                var bestCore = Float.POSITIVE_INFINITY
                var bestFrame = cf
                for (fi in winLo..winHi) {
                    val ad = key.centerAnisotropicDistance(fx[fi], fy[fi], profile.colPitch, profile.rowPitch)
                    if (ad < bestAniso) {
                        bestAniso = ad
                        bestCore = key.normalizedDistance(fx[fi], fy[fi], profile.colPitch, profile.rowPitch)
                        bestFrame = fi
                    }
                }
                if (isStart) {
                    bestAniso = key.centerAnisotropicDistance(fx[0], fy[0], profile.colPitch, profile.rowPitch)
                    bestCore = key.normalizedDistance(fx[0], fy[0], profile.colPitch, profile.rowPitch)
                    bestFrame = 0
                } else if (isEnd) {
                    bestAniso = key.centerAnisotropicDistance(fx[m - 1], fy[m - 1], profile.colPitch, profile.rowPitch)
                    bestCore = key.normalizedDistance(fx[m - 1], fy[m - 1], profile.colPitch, profile.rowPitch)
                    bestFrame = m - 1
                }

                val localTurn = max(turnRad[bestFrame], if (kIdx == repEvent.primaryKey) clusterMaxTurn else turnRad[bestFrame] * 0.85f)
                val localCurv = curv[bestFrame]
                val localDwell = dwell[bestFrame]
                val localSpeed = relSpeed[bestFrame]
                val localDecel = (-accel[bestFrame]).coerceAtLeast(0f)

                // 判断是否为拐角后的顺带擦边键（post-turn graze）：主拐点在另一个相邻键且当前帧在主拐点之后、转角明显更小。
                val isPostTurnGraze = !isStart && !isEnd &&
                    clusterMaxTurn >= 0.80f &&
                    kIdx != repEvent.primaryKey &&
                    bestFrame > repEvent.frame &&
                    turnRad[bestFrame] < clusterMaxTurn * 0.55f

                // 计算目标键对数几率 z：
                val turnSignal = ((localTurn - 0.24f) / 1.15f).coerceIn(0f, 1.25f) +
                    (localCurv * 0.12f).coerceAtMost(0.35f)
                val straightness = (1f - (localTurn / 0.36f)).coerceIn(0f, 1f)
                val fastPassPenalty = straightness * (0.85f + 1.45f * localSpeed.coerceIn(0.6f, 1.8f))

                var z: Float
                if (isStart || isEnd) {
                    // 起止锚点局部聚焦在真实落指/抬指坐标：键中心 ~97%，压键缝时双键共同竞争 (~85%)，未触及的邻键中心仅保留 ~2.7% 偏手兜底。
                    z = 3.55f - 3.60f * bestCore - 5.20f * bestAniso * bestAniso
                } else {
                    z = -1.35f
                    z += 3.55f * turnSignal
                    z += 1.55f * localDwell
                    z += 0.55f * localDecel
                    z -= fastPassPenalty
                    if (isPostTurnGraze) z -= 1.15f
                    // 距离衰减：落在键核心区内不扣分，越偏离中心/邻键越衰减。
                    z -= 2.35f * bestCore + 1.10f * bestAniso * bestAniso
                }

                val prob = sigmoid(z).coerceIn(0.005f, 0.995f)
                if (prob > peakOut[kIdx]) peakOut[kIdx] = prob
                hypotheses += KeyTargetHypothesis(
                    keyIndex = kIdx,
                    targetProb = prob,
                    anisotropicDist = bestAniso,
                    dwellEvidence = localDwell,
                    turnAngleRad = localTurn,
                )
            }

            hypotheses.sortByDescending { it.targetProb }
            val kept = hypotheses.take(5)
            val topProb = kept.firstOrNull()?.targetProb ?: 0.01f
            val slotAct = when {
                isStart || isEnd -> max(0.95f, topProb)
                else -> (topProb + 0.12f * max(0f, clusterMaxDwell)).coerceIn(0.01f, 0.99f)
            }
            // 同一拐角连续产出两个邻键的代价：尖锐单折角更高（抑制多键），平缓或有减速的槽位较低（保留真邻键连输）。
            val multiCost = when {
                isStart || isEnd -> 1.15f
                clusterMaxTurn >= 1.40f && clusterMaxDwell <= 0.1f -> 1.75f
                else -> 1.05f
            }

            slots += GlideAnchorSlot(
                slotIndex = slotIdx,
                centerFrame = cf,
                x = sx,
                y = sy,
                isStart = isStart,
                isEnd = isEnd,
                slotActivationProb = slotAct,
                multiEmitCost = multiCost,
                hypotheses = kept,
            )
        }

        // 第四步：基于布局共线矩阵的几何直穿复核：
        // 若槽位 s 处于前后两个高置信锚点键 A -> B 的直线必经共线键 M 上，且无明显转向与停留，进一步压低激活概率！
        for (idx in 1 until slots.size - 1) {
            val slot = slots[idx]
            val topHyp = slot.hypotheses.firstOrNull() ?: continue
            if (topHyp.turnAngleRad >= 0.42f || topHyp.dwellEvidence >= 0.28f) continue
            // 向前/向后找最近的高激活锚点
            val prevAnchor = (idx - 1 downTo 0).firstOrNull { slots[it].slotActivationProb >= 0.55f } ?: 0
            val nextAnchor = (idx + 1 until slots.size).firstOrNull { slots[it].slotActivationProb >= 0.55f } ?: slots.lastIndex
            val fromK = slots[prevAnchor].hypotheses.firstOrNull()?.keyIndex ?: continue
            val toK = slots[nextAnchor].hypotheses.firstOrNull()?.keyIndex ?: continue
            if (profile.isCollinearPassThrough(fromK, topHyp.keyIndex, toK)) {
                val dampedHyps = slot.hypotheses.map { h ->
                    if (profile.isCollinearPassThrough(fromK, h.keyIndex, toK)) {
                        val damped = (h.targetProb * 0.28f).coerceAtLeast(0.008f)
                        h.copy(targetProb = damped)
                    } else h
                }.sortedByDescending { it.targetProb }
                val newTop = dampedHyps.firstOrNull()?.targetProb ?: topHyp.targetProb
                slots[idx] = GlideAnchorSlot(
                    slotIndex = slot.slotIndex,
                    centerFrame = slot.centerFrame,
                    x = slot.x,
                    y = slot.y,
                    isStart = false,
                    isEnd = false,
                    slotActivationProb = min(slot.slotActivationProb * 0.32f, newTop),
                    multiEmitCost = slot.multiEmitCost + 0.5f,
                    hypotheses = dampedHyps,
                )
            }
        }
        // 同步复核后的每键峰值概率（保留被共线压制后的真实目标概率上限）。
        peakOut.fill(0f)
        for (slot in slots) {
            for (h in slot.hypotheses) {
                if (h.targetProb > peakOut[h.keyIndex]) peakOut[h.keyIndex] = h.targetProb
            }
        }
        return slots
    }

    /** 由高置信起止与拐角槽位估计整笔平移偏手（至少 3 个锚点方向一致才启用，防短划过拟合）。 */
    private fun estimateHandBias(profile: LayoutProfile, slots: List<GlideAnchorSlot>): Pair<Float, Float> {
        val anchors = slots.filter { it.slotActivationProb >= 0.72f && it.hypotheses.isNotEmpty() }
        if (anchors.size < 3) return 0f to 0f
        var sumDx = 0f
        var sumDy = 0f
        var weightSum = 0f
        for (s in anchors) {
            val top = s.hypotheses.firstOrNull() ?: continue
            val secondProb = s.hypotheses.getOrNull(1)?.targetProb ?: 0f
            // 仅采用主目标明显占优的清晰锚点估计偏手，避免歧义边界点拉偏。
            if (top.targetProb - secondProb < 0.22f) continue
            val k = profile.keys[top.keyIndex]
            val w = top.targetProb
            sumDx += (s.x - k.centerX) * w
            sumDy += (s.y - k.centerY) * w
            weightSum += w
        }
        if (weightSum < 2.1f) return 0f to 0f
        val meanDx = sumDx / weightSum
        val meanDy = sumDy / weightSum
        // 死区滤波：小于 0.12 键距的微差不挪动；最大不超过 0.50 键距。
        val maxBiasX = (profile.colPitch * 0.50f).coerceAtLeast(0f)
        val maxBiasY = (profile.rowPitch * 0.50f).coerceAtLeast(0f)
        val bx = if (abs(meanDx) < profile.colPitch * 0.12f) 0f else meanDx.coerceAtLeast(-maxBiasX).coerceAtMost(maxBiasX)
        val by = if (abs(meanDy) < profile.rowPitch * 0.12f) 0f else meanDy.coerceAtLeast(-maxBiasY).coerceAtMost(maxBiasY)
        return bx to by
    }

    /**
     * 计算轨迹整体几何质量评分 Q(tau) in [0, 1]：
     * - 锚点落点精准度（起点、终点与显著拐点离最近键中心的接近程度）；
     * - 锚点之间的走线平直度（无多余蛇形游走与冲过头折返）。
     */
    private fun estimateTrajectoryQuality(
        profile: LayoutProfile,
        fx: FloatArray,
        fy: FloatArray,
        frameStep: Float,
        turnRad: FloatArray,
        slots: List<GlideAnchorSlot>,
    ): Float {
        if (slots.isEmpty()) return 0.5f
        val anchors = slots.filter { it.isStart || it.isEnd || it.slotActivationProb >= 0.62f }
        var distSum = 0f
        for (s in anchors) {
            val d = s.hypotheses.firstOrNull()?.anisotropicDist ?: 1.2f
            distSum += d
        }
        val meanAnchorDist = distSum / anchors.size.coerceAtLeast(1)
        val anchorScore = (1.12f - meanAnchorDist * 1.15f).coerceIn(0.05f, 1.0f)

        // 计算相邻锚点之间的实际弧长与直线弦长之比（迂回度 detourRatio）。
        var chordSum = 0f
        var arcSum = 0f
        for (i in 0 until anchors.size - 1) {
            val a = anchors[i]
            val b = anchors[i + 1]
            val chord = hypot(b.x - a.x, b.y - a.y)
            val arc = (b.centerFrame - a.centerFrame).coerceAtLeast(0) * frameStep
            chordSum += chord
            arcSum += arc
        }
        val detourRatio = if (chordSum > 1f) (arcSum / chordSum).coerceAtLeast(1f) else 1f
        val straightScore = (1.35f - (detourRatio - 1f) * 1.85f).coerceIn(0.10f, 1.0f)

        // 统计低置信度微抖拐弯数量（过多杂乱摆动说明极度潦草）。
        var jitterTurns = 0
        for (t in turnRad) if (t in 0.35f..0.75f) jitterTurns++
        val jitterRatio = jitterTurns.toFloat() / fx.size.coerceAtLeast(1)
        val smoothnessScore = (1.0f - jitterRatio * 1.6f).coerceIn(0.15f, 1.0f)

        return (0.48f * anchorScore + 0.32f * straightScore + 0.20f * smoothnessScore).coerceIn(0.05f, 0.98f)
    }

    private fun localTurnAngle(fx: FloatArray, fy: FloatArray, i: Int, span: Int): Float {
        val lo = (i - span).coerceAtLeast(0)
        val hi = (i + span).coerceAtMost(fx.lastIndex)
        if (lo == i || hi == i) return 0f
        return vectorAngle(fx[i] - fx[lo], fy[i] - fy[lo], fx[hi] - fx[i], fy[hi] - fy[i])
    }

    private fun vectorAngle(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val la = hypot(ax, ay)
        val lb = hypot(bx, by)
        if (la < 1e-3f || lb < 1e-3f) return 0f
        val cosVal = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
        return acos(cosVal)
    }

    private fun sigmoid(z: Float): Float = when {
        z >= 12f -> 0.999994f
        z <= -12f -> 0.000006f
        else -> 1f / (1f + exp(-z))
    }

    private fun isMonotonicValidTime(ts: LongArray, n: Int): Boolean {
        if (n < 2 || ts[n - 1] < ts[0]) return false
        for (i in 1 until n) if (ts[i] < ts[i - 1]) return false
        return true
    }

    private fun emptyTrajectory(profile: LayoutProfile) = AnalyzedTrajectory(
        cleanedXs = FloatArray(0),
        cleanedYs = FloatArray(0),
        cleanedTs = null,
        frameX = FloatArray(0),
        frameY = FloatArray(0),
        effectiveArcLength = 0f,
        pathLengthInKeys = 0f,
        relativeSpeed = FloatArray(0),
        tangentialAccel = FloatArray(0),
        turnAngleRad = FloatArray(0),
        curvature = FloatArray(0),
        dwellEvidence = FloatArray(0),
        slots = emptyList(),
        peakKeyTargetProb = FloatArray(profile.keyCount),
        handBiasX = 0f,
        handBiasY = 0f,
        trajectoryQuality = 0f,
        trimmedHead = false,
        trimmedTail = false,
    )

    private fun singlePointTrajectory(
        profile: LayoutProfile,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray?,
    ): AnalyzedTrajectory {
        val x = xs.firstOrNull() ?: 0f
        val y = ys.firstOrNull() ?: 0f
        val peak = FloatArray(profile.keyCount)
        val k = profile.nearestKeyAt(x, y, 1.5f)
        val hyps = if (k >= 0) {
            peak[k] = 0.95f
            listOf(KeyTargetHypothesis(k, 0.95f, 0f, 0f, 0f))
        } else emptyList()
        val slot = GlideAnchorSlot(0, 0, x, y, isStart = true, isEnd = true, slotActivationProb = 0.95f, multiEmitCost = 2f, hypotheses = hyps)
        return AnalyzedTrajectory(
            cleanedXs = xs,
            cleanedYs = ys,
            cleanedTs = ts,
            frameX = floatArrayOf(x),
            frameY = floatArrayOf(y),
            effectiveArcLength = 0f,
            pathLengthInKeys = 0f,
            relativeSpeed = floatArrayOf(1f),
            tangentialAccel = floatArrayOf(0f),
            turnAngleRad = floatArrayOf(0f),
            curvature = floatArrayOf(0f),
            dwellEvidence = floatArrayOf(0f),
            slots = listOf(slot),
            peakKeyTargetProb = peak,
            handBiasX = 0f,
            handBiasY = 0f,
            trajectoryQuality = 0.5f,
            trimmedHead = false,
            trimmedTail = false,
        )
    }
}
