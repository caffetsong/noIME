package com.kingzcheung.xime.service

/**
 * 输入法引擎准备失败后怎么办（12-13 P0 排查 R02）。以前失败了就「3 秒后自动重试」，没有次数上限：
 * 词库或某个方案坏了、每次都失败时，键盘永远停在「正在加载词库」，一个字也打不了，只能换别的输入法。
 *
 * 现在：第一次失败 3 秒后原样再试；第二次失败换成可用方案里的第一个再试（不改用户保存的方案）；
 * 还失败就停，键盘区换成不经过引擎的基础键盘（字母、数字、符号、空格、删除、回车，直接上屏），
 * 并给「重试」。之后每次弹出键盘最多隔 [RETRY_ON_SHOW_MS] 再试一次，成功就回到正常键盘。
 * 引擎卡在原生调用里（不抛异常、看门狗报超时）时同样先给基础键盘，准备做完再自动换回来。
 *
 * 只记次数和时间，不碰引擎；[now] 只为单测可控。
 */
internal class EngineStartupRecovery(private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    sealed interface Step {
        /** 等 [delayMs] 再准备一次；[safeSchema]：这次不切用户保存的方案，用可用方案里的第一个。 */
        data class Retry(val delayMs: Long, val safeSchema: Boolean) : Step
        /** 不再自动重试：给基础键盘。 */
        data object BasicKeyboard : Step
    }

    private var failures = 0
    private var gaveUpAt: Long? = null

    /** 已经停了自动重试、正在用基础键盘。 */
    @get:Synchronized val unavailable: Boolean get() = gaveUpAt != null

    /** 这一次准备是否该绕开用户保存的方案（前面已经失败过两次）。 */
    @get:Synchronized val useSafeSchema: Boolean get() = failures >= SAFE_SCHEMA_AFTER

    @get:Synchronized val failureCount: Int get() = failures

    @Synchronized fun onFailure(): Step {
        failures++
        return when {
            failures < SAFE_SCHEMA_AFTER -> Step.Retry(FIRST_RETRY_MS, safeSchema = false)
            failures == SAFE_SCHEMA_AFTER -> Step.Retry(SAFE_RETRY_MS, safeSchema = true)
            else -> { gaveUpAt = now(); Step.BasicKeyboard }
        }
    }

    /** 准备卡住没返回（看门狗）：先给基础键盘，准备还在后台跑，做完了由 [onSuccess] 换回。 */
    @Synchronized fun onStalled() { if (gaveUpAt == null) gaveUpAt = now() }

    @Synchronized fun onSuccess() { failures = 0; gaveUpAt = null }

    /** 弹出键盘时要不要再试：没停过就照旧（交给原来的逻辑）；停过的隔 [RETRY_ON_SHOW_MS] 才再试一次。 */
    @Synchronized fun mayRetryOnShow(): Boolean = gaveUpAt?.let { now() - it >= RETRY_ON_SHOW_MS } ?: true

    /** 用户点「重试」：马上再试一次，失败了照样回到基础键盘，不会又连着自动重试。 */
    @Synchronized fun manualRetry() { if (gaveUpAt != null) gaveUpAt = now() }

    companion object {
        const val FIRST_RETRY_MS = 3_000L
        const val SAFE_RETRY_MS = 5_000L
        const val SAFE_SCHEMA_AFTER = 2
        const val RETRY_ON_SHOW_MS = 60_000L
    }
}
