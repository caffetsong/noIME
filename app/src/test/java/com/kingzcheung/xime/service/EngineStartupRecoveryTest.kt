package com.kingzcheung.xime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P0 不变量「引擎坏了也能打字」：失败有上限，不会永远停在加载页（12-13 P0 排查 R02）。 */
class EngineStartupRecoveryTest {
    private var clock = 0L
    private val recovery = EngineStartupRecovery { clock }

    @Test
    fun `连续失败最多自动重试两次，第二次换安全方案，之后给基础键盘`() {
        assertEquals(EngineStartupRecovery.Step.Retry(3_000L, safeSchema = false), recovery.onFailure())
        assertFalse(recovery.useSafeSchema)
        assertEquals(EngineStartupRecovery.Step.Retry(5_000L, safeSchema = true), recovery.onFailure())
        assertTrue(recovery.useSafeSchema)
        assertFalse(recovery.unavailable)
        assertEquals(EngineStartupRecovery.Step.BasicKeyboard, recovery.onFailure())
        assertTrue(recovery.unavailable)
        // 再失败多少次都不会回到自动重试（以前是无限重试）
        repeat(50) { assertEquals(EngineStartupRecovery.Step.BasicKeyboard, recovery.onFailure()) }
    }

    @Test
    fun `停了以后弹出键盘隔一分钟才再试，成功就恢复`() {
        repeat(3) { recovery.onFailure() }
        assertFalse(recovery.mayRetryOnShow())
        clock += 59_999L
        assertFalse(recovery.mayRetryOnShow())
        clock += 1L
        assertTrue(recovery.mayRetryOnShow())
        recovery.manualRetry()
        assertFalse(recovery.mayRetryOnShow())
        recovery.onSuccess()
        assertFalse(recovery.unavailable)
        assertFalse(recovery.useSafeSchema)
        assertTrue(recovery.mayRetryOnShow())
        assertEquals(EngineStartupRecovery.Step.Retry(3_000L, safeSchema = false), recovery.onFailure())
    }

    @Test
    fun `卡住没返回先给基础键盘，做完换回`() {
        recovery.onStalled()
        assertTrue(recovery.unavailable)
        recovery.onSuccess()
        assertFalse(recovery.unavailable)
    }

    @Test
    fun `没停过时弹出键盘照旧可以准备`() {
        assertTrue(recovery.mayRetryOnShow())
        recovery.onFailure()
        assertTrue(recovery.mayRetryOnShow())
    }
}
