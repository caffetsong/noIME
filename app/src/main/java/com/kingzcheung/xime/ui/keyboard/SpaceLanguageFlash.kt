package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 换了语言或布局后，空格先写出名字（「中文26键」「英文」…），停一会儿再淡成空格图标（像 iOS）。
 * 原来给「功能键不显示提示字」开着、26 键中文和英文看起来一样时认出当前语言（用户 11-09）；
 * 12-13 他：群友嫌空格上一直写布局名多余，默认改成换布局时写 1 秒多再淡掉（开关「空格上的布局名换布局后淡出」）。
 *
 * 只记本进程里上一次的语言名：第一次弹出键盘、同一语言重开键盘、去数字/符号键盘再回来都不闪；
 * 整个键盘换了布局（空格键重建）也按语言名比，不会误闪。
 */
internal object SpaceLanguageFlash {
    /** 写满的时间：他要「过一两秒就消失」，写满 1.2 秒再用 0.6 秒淡掉，一共 1.8 秒。 */
    const val HOLD_MS = 1200L
    const val FADE_MS = 600L

    data class Flash(val name: String, val startMs: Long)

    private var lastName: String? = null

    /** 当前这次闪示；各块空格（包括刚重建的）按它和自己的语言名决定画不画。 */
    var current by mutableStateOf<Flash?>(null)
        private set

    /**
     * 平时空格上一直写名字吗：只看「空格上的布局名换布局后淡出」一个开关。开着只留图标、换语言/布局时闪一下；关着一直写。
     * 以前「功能键不显示提示字」开着时这个开关怎么拨都一样（12-17 他：「这个设置是不生效的」）：
     * 现在布局名只归这一项管，「功能键不显示提示字」管删除、重输、清空和按住空格移光标的提示字。
     */
    fun alwaysShowsName(spaceNameFade: Boolean): Boolean = !spaceNameFade

    /** 数字/符号键盘的「空格」和分体右半边的空名不算语言。 */
    fun isLanguageName(name: String): Boolean = name.isNotBlank() && name != "空格"

    /** 空格键拿到语言名时调。和上一次不同才闪。 */
    fun observe(name: String, nowMs: Long) {
        if (!isLanguageName(name)) return
        val previous = lastName
        lastName = name
        if (previous != null && previous != name) current = Flash(name, nowMs)
    }

    /** 这块空格此刻语言名该画多实：1 全实，0 不画。 */
    fun alpha(flash: Flash?, name: String, nowMs: Long): Float {
        if (flash == null || flash.name != name) return 0f
        val elapsed = (nowMs - flash.startMs).coerceAtLeast(0L)
        return when {
            elapsed < HOLD_MS -> 1f
            elapsed < HOLD_MS + FADE_MS -> 1f - (elapsed - HOLD_MS).toFloat() / FADE_MS
            else -> 0f
        }
    }

    internal fun resetForTest() {
        lastName = null
        current = null
    }
}
