package com.kingzcheung.xime.clipboard.sync.wetype

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 真实服务端联调（默认跳过；WXIME_LIVE=1 时运行）：
 * 用新的 SDK 移植客户端创建身份、注册 uin、再用已有 uin 重新握手并发一次 /api_v2（非法匹配码应得到业务错误）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WxClientLiveTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun registerAndReopenSession() {
        assumeTrue("设置 WXIME_LIVE=1 才跑真实服务端联调", System.getenv("WXIME_LIVE") == "1")
        val ctx = app
        WetypeCredentials.saveIdentity(ctx, WetypeCredentials.newIdentity(ctx, "NoIME Robolectric"))
        try {
            val client = WxClient(ctx)
            val uin = client.register()
            println("WX LIVE registered uin=$uin")
            assertTrue(uin > 0)
            val saved = WetypeCredentials.identity(ctx)
            assertNotNull(saved)
            assertEquals(uin, saved!!.uin)
            assertTrue(saved.serverKey.isNotEmpty())

            // 第二个客户端走已有 uin 的 /oauth_pubkey_v2 → /api_v2（cmd31 非法匹配码），应得到业务错误而不是解析/网络错误。
            val second = WxClient(ctx)
            val failure = runBlocking { runCatching { second.join("000000") } }.exceptionOrNull()
            println("WX LIVE join(000000) -> $failure")
            assertTrue("expected WxException but was $failure", failure is WxException)
        } finally {
            WetypeCredentials.clear(ctx)
        }
    }
}
