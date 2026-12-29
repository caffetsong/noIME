package com.kingzcheung.xime.util

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 系统不让输入法联网时，解析域名抛 SecurityException；异步请求里没人接得住，以前键盘整个退出。 */
class NetworkPermissionTest {
    private val denied = SecurityException("Permission denied (missing INTERNET permission?)")
    private val crashed = CompletableFuture<Throwable>()
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun watch() = Thread.setDefaultUncaughtExceptionHandler { _, error -> crashed.complete(error) }
    @After fun restore() = Thread.setDefaultUncaughtExceptionHandler(before)

    private fun client() = OkHttpClient.Builder().dns(object : Dns {
        override fun lookup(hostname: String) = throw denied
    })
    private val request = Request.Builder().url("https://example.invalid/").build()

    private fun OkHttpClient.ask(): CompletableFuture<IOException> {
        val failed = CompletableFuture<IOException>()
        newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { failed.complete(e) }
            override fun onResponse(call: Call, response: Response) { response.close() }
        })
        return failed
    }

    /** 留着证明这一层有用：没有它，同一件事会让进程退出。 */
    @Test fun withoutTheGuardTheProcessWouldDie() {
        client().build().ask()
        assertSame(denied, crashed.get(5, TimeUnit.SECONDS))
    }

    @Test fun aRequestJustFails() {
        val failure = client().addInterceptor(networkPermissionGuard).build().ask().get(5, TimeUnit.SECONDS)
        assertSame(denied, failure.cause)
        Thread.sleep(200)
        assertTrue("uncaught: ${crashed.getNow(null)}", !crashed.isDone)
    }

    @Test fun aWebSocketJustFails() {
        val failed = CompletableFuture<Throwable>()
        client().addInterceptor(networkPermissionGuard).build().newWebSocket(request, object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { failed.complete(t) }
        })
        assertTrue(failed.get(5, TimeUnit.SECONDS) is IOException)
        Thread.sleep(200)
        assertTrue("uncaught: ${crashed.getNow(null)}", !crashed.isDone)
    }

    /** 新加的异步请求也要带上：文件里有 enqueue、newWebSocket 或 SSE 又自己建客户端的，必须用这一层。 */
    @Test fun everyAsynchronousClientHasTheGuard() {
        val sources = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 100)
        val bare = sources.filter { file ->
            val text = file.readText()
            val asks = Regex("""\.enqueue\(object : (okhttp3\.)?Callback|\.newWebSocket\(|EventSources\.createFactory""").containsMatchIn(text)
            asks && Regex("""OkHttpClient(\.Builder)?\(\)""").findAll(text)
                .any { !text.substring(it.range.last).trimStart(')', ' ', '\n').startsWith(".addInterceptor(") }
        }.map { it.name }
        assertEquals(emptyList<String>(), bare)
    }
}
