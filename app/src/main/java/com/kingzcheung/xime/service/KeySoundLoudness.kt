package com.kingzcheung.xime.service

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 按键音听起来有多响，以及把一段音调到该有的响度。内置几套和用户导入的录音都走这里。
 *
 * 只比能量（K 加权 50 ms）不够：几套对得分毫不差，听起来仍差 5–8 dB——30 ms 的单音比 140 ms、按下和回弹两声、
 * 频率铺得很宽的实录轻得多。这里按 ISO 532-1 时变响度的思路算：分成三分之一倍频程，每段先压缩再相加（频率越宽越响），
 * 再过一快一慢两个时间常数（越长越响），取最大值。和 ISO 532-1（mosqito）比 52 段真实按键声，误差标准差 0.7 dB，
 * K 加权 50 ms 是 3.1 dB。
 */
object KeySoundLoudness {
    /**
     * 每个键该有多响：照默认音色 Rain75 实录定的，空格、回车本来就比字母响一些。别的音色同一个键都调到这里，
     * 换音色不会忽大忽小，同一套里各键的差别也还在。
     */
    fun targetDb(slot: KeySoundSlot): Double = when (slot) {
        KeySoundSlot.STANDARD, KeySoundSlot.DELETE -> -6.5
        KeySoundSlot.SPACE -> -2.5
        KeySoundSlot.ENTER -> -3.5
    }

    /** 峰值上限 -1 dBFS，不削波。 */
    const val PEAK_CEILING = 0.8912509f
    /** 冲击特别尖的录音最多把尖峰压下这么多，再多会听出失真，宁可轻一点。 */
    private const val MAX_LIMIT_DB = 6.0
    /** 最多放大这么多，几乎没声音的录音不至于放大成一片底噪。 */
    private const val MAX_BOOST_DB = 42.0
    private const val TOLERANCE_DB = 0.05

    private const val BAND_Q = 4.3
    private const val COMPRESSION = 0.28
    private const val ENERGY_TAU = 0.002
    private const val FAST_TAU = 0.0035
    private const val SLOW_TAU = 0.070
    private const val FAST_SHARE = 0.47
    private const val FLOOR = 1e-14
    /** 音停了以后慢的那一路还在涨，多算 50 ms。 */
    private const val TAIL_SECONDS = 0.05

    /** 200 Hz 到 12.8 kHz，三分之一倍频程一段；手机、平板的喇叭放不出更低的声音。 */
    private val BANDS = DoubleArray(19) { 200.0 * 2.0.pow(it / 3.0) }

    /** 听起来的响度，单位 dB，只用来互相比较：同一段音放大 6 dB，这个数就大 6。没有声音时是负无穷。 */
    fun levelDb(samples: FloatArray, sampleRate: Int = CustomKeySounds.TARGET_SR): Double {
        if (samples.none { it != 0f }) return Double.NEGATIVE_INFINITY
        val total = DoubleArray(samples.size + (TAIL_SECONDS * sampleRate).roundToInt())
        val energyStep = 1.0 - exp(-1.0 / (ENERGY_TAU * sampleRate))
        for (center in BANDS) {
            if (center >= sampleRate * 0.45) break
            val w = 2.0 * PI * center / sampleRate
            val alpha = sin(w) / (2.0 * BAND_Q)
            val b0 = alpha / (1.0 + alpha)
            val a1 = -2.0 * cos(w) / (1.0 + alpha)
            val a2 = (1.0 - alpha) / (1.0 + alpha)
            val weight = earWeight(center)
            var p1 = 0.0; var p2 = 0.0; var q1 = 0.0; var q2 = 0.0
            var energy = 0.0
            for (i in total.indices) {
                // 同一个带通过两遍，段与段之间分得开。
                val x = if (i < samples.size) samples[i].toDouble() else 0.0
                val u = b0 * x + p1
                p1 = p2 - a1 * u
                p2 = -b0 * x - a2 * u
                val y = b0 * u + q1
                q1 = q2 - a1 * y
                q2 = -b0 * u - a2 * y
                energy += energyStep * (y * y - energy)
                total[i] += (weight * energy + FLOOR).pow(COMPRESSION)
            }
        }
        val fastStep = 1.0 - exp(-1.0 / (FAST_TAU * sampleRate))
        val slowStep = 1.0 - exp(-1.0 / (SLOW_TAU * sampleRate))
        var fast = 0.0
        var slow = 0.0
        var loudest = 0.0
        for (v in total) {
            fast += fastStep * (v - fast)
            slow += slowStep * (v - slow)
            loudest = max(loudest, FAST_SHARE * fast + (1.0 - FAST_SHARE) * slow)
        }
        return 10.0 / COMPRESSION * log10(loudest)
    }

    /** 把 [samples] 调到 [targetDb] 那么响；尖峰超过上限时平滑压低，压完再量一次补回来。 */
    fun matched(samples: FloatArray, targetDb: Double, sampleRate: Int = CustomKeySounds.TARGET_SR): FloatArray {
        val peak = samples.maxOfOrNull { abs(it) } ?: 0f
        val level = levelDb(samples, sampleRate)
        if (peak <= 0f || !level.isFinite()) return samples.copyOf()
        val maxGain = min(MAX_BOOST_DB, 20.0 * log10(PEAK_CEILING.toDouble() / peak) + MAX_LIMIT_DB)
        var gain = min(targetDb - level, maxGain)
        var out = limited(samples, gain, sampleRate)
        repeat(6) {
            val error = targetDb - levelDb(out, sampleRate)
            if (abs(error) < TOLERANCE_DB || (error > 0 && gain >= maxGain)) return out
            gain = min(gain + error, maxGain)
            out = limited(samples, gain, sampleRate)
        }
        return out
    }

    /** 放大后把超过上限的地方前后 2 ms 一起平滑压低：波形不变形，听不出削波。 */
    private fun limited(samples: FloatArray, gainDb: Double, sampleRate: Int): FloatArray {
        val gain = 10.0.pow(gainDb / 20.0).toFloat()
        val out = FloatArray(samples.size) { samples[it] * gain }
        if (out.all { abs(it) <= PEAK_CEILING }) return out
        val half = (0.002 * sampleRate).roundToInt().coerceAtLeast(1)
        val lowest = FloatArray(out.size) { 1f }
        for (i in out.indices) {
            val needed = PEAK_CEILING / max(abs(out[i]), PEAK_CEILING)
            if (needed < 1f) for (j in max(0, i - half)..min(out.lastIndex, i + half)) lowest[j] = min(lowest[j], needed)
        }
        val sums = DoubleArray(out.size + 1)
        for (i in out.indices) sums[i + 1] = sums[i] + lowest[i]
        for (i in out.indices) {
            val from = max(0, i - half)
            val to = min(out.size, i + half + 1)
            out[i] = (out[i] * ((sums[to] - sums[from]) / (to - from)).toFloat()).coerceIn(-PEAK_CEILING, PEAK_CEILING)
        }
        return out
    }

    /** 耳朵对这个频率有多敏感（A 计权），按能量算。 */
    private fun earWeight(hz: Double): Double {
        val f2 = hz * hz
        val a = 12194.0.pow(2) * f2 * f2 /
            ((f2 + 20.6 * 20.6) * kotlin.math.sqrt((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) * (f2 + 12194.0.pow(2)))
        return a * a * 1.58
    }
}
