package com.kingzcheung.xime.settings

import kotlin.math.abs

/**
 * 振动强度几档（用户 12-07：设置要像产品，不要工程参数）。原来「按键振动时长 0–100 ms」「按键振动振幅 0–255」
 * 「长按振动时长」「长按振动振幅」四条滑条，用户得懂马达参数才会调，而且多数机器上只有其中一种起作用
 * （线性马达只认振幅，老马达只认时长）。合成「点按振动」「长按振动」两条强度滑条：每档同时定好时长和振幅，
 * 机器认哪个就用哪个，拖到哪一档手机就按那档振一下。存的仍是原来的四个值，键盘读法不变。
 * 第 0 档 =「默认」（两个值都是 0，和原来一样用系统/马达的默认振动）。
 */
internal object VibrationStrength {
    val LEVELS = 0..5
    private val DURATION_MS = intArrayOf(0, 8, 14, 22, 32, 45)
    private val AMPLITUDE = intArrayOf(0, 50, 100, 150, 200, 255)

    /** 存着的值能有多大：老滑条的上限（时长 0–100 ms，振幅 0–255）。备份里、旧版本写进来的超出值读时钳住，
     *  负数或 0 振幅以外的怪值送进 VibrationEffect.createOneShot 会抛异常，按键反馈就崩（#1035）。 */
    const val MAX_DURATION_MS = 100
    const val MAX_AMPLITUDE = 255

    fun safeDuration(stored: Int): Int = stored.coerceIn(0, MAX_DURATION_MS)

    fun safeAmplitude(stored: Int): Int = stored.coerceIn(0, MAX_AMPLITUDE)

    fun label(level: Int): String = when (level) {
        0 -> "默认"
        1 -> "很轻"
        2 -> "轻"
        3 -> "中"
        4 -> "强"
        else -> "很强"
    }

    /**
     * 一档写成的（时长，振幅）。[primitives]：马达自己定时长，只写振幅；[amplitudeControl] false：调不了振幅，只写时长。
     */
    fun values(level: Int, primitives: Boolean, amplitudeControl: Boolean): Pair<Int, Int> {
        val i = level.coerceIn(0, DURATION_MS.size - 1)
        val duration = if (primitives) 0 else DURATION_MS[i]
        val amplitude = if (primitives || amplitudeControl) AMPLITUDE[i] else 0
        return duration to amplitude
    }

    /** 存着的两个值离哪一档最近（以前在四条滑条上调过的值也落到一档上显示）。 */
    fun levelOf(duration: Int, amplitude: Int, primitives: Boolean): Int {
        if (duration <= 0 && amplitude <= 0) return 0
        val byAmplitude = primitives || duration <= 0
        val table = if (byAmplitude) AMPLITUDE else DURATION_MS
        val value = if (byAmplitude) amplitude else duration
        return (1 until table.size).minBy { abs(table[it] - value) }
    }
}
