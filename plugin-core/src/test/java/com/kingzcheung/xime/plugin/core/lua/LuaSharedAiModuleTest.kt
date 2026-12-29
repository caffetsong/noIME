package com.kingzcheung.xime.plugin.core.lua

import com.kingzcheung.xime.plugin.core.config.PluginConfigStore
import com.kingzcheung.xime.plugin.core.lua.http.HttpHostApi
import com.kingzcheung.xime.plugin.core.lua.http.HttpResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.luaj.vm2.LuaValue
import java.io.File
import java.util.Locale

/**
 * 翻译只有一套在线实现（宿主内置 require("cyime_ai")，12-14 查重复实现）：
 * 翻译栏和 AI 改写的「翻译」（剪贴板长按「翻译」也走它）对同一句发出的请求一模一样；
 * 插件 libs/ 里放个同名文件也盖不掉宿主这份。
 */
class LuaSharedAiModuleTest {

    private var savedLocale: Locale = Locale.getDefault()
    @Before fun chineseInterface() { savedLocale = Locale.getDefault(); Locale.setDefault(Locale.SIMPLIFIED_CHINESE) }
    @After fun restoreLocale() { Locale.setDefault(savedLocale) }

    private class Store : PluginConfigStore {
        private val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private class Recorder(private val reply: String) : HttpHostApi {
        val urls = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        val headers = mutableListOf<Map<String, String>>()
        override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMillis: Int?): HttpResponse {
            urls += url
            this.headers += headers
            bodies += body?.toString(Charsets.UTF_8).orEmpty()
            return HttpResponse(status = 200, body = """{"choices":[{"message":{"content":"$reply"}}]}""".toByteArray())
        }
        override fun lastError(): String? = null
    }

    private fun connection() = Store().apply {
        set("apiKey", "test-key-000000")
        set("baseUrl", "https://api.example.com/v1/")
        set("model", "m1")
        set("customHeaders", "X-Title: CyIME")
    }

    private fun runtime(id: String, dir: String, store: PluginConfigStore, http: HttpHostApi): LuaScriptRuntime {
        val runtime = LuaScriptRuntime(id, File(dir), "main.lua", store, httpHostApi = http)
        assertTrue("$dir/main.lua 应能加载", runtime.load())
        return runtime
    }

    @Test
    fun `翻译栏和 AI 改写的翻译发同一个请求`() {
        val text = "明天上午十点在三楼开会"
        // 翻译栏（没有流式接口时整段请求）
        val barHttp = Recorder("We have a meeting.")
        val bar = runtime("com.kingzcheung.xime.plugin.translate", "../plugins/translate", connection(), barHttp)
        bar.call("onPanelInput", LuaValue.valueOf(text))
        bar.call("onPanelAction", LuaValue.valueOf("generate"))
        // AI 改写 › 翻译
        val rewriteHttp = Recorder("We have a meeting at ten tomorrow morning on the third floor.")
        val rewrite = runtime("com.kingzcheung.xime.plugin.ai_rewrite", "../plugins/ai-rewrite", connection(), rewriteHttp)
        rewrite.call("getPanelState", LuaValue.valueOf(text))
        rewrite.call("onPanelAction", LuaValue.valueOf("mode:translate"))

        assertEquals(1, barHttp.bodies.size)
        assertEquals(1, rewriteHttp.bodies.size)
        assertEquals("https://api.example.com/v1/chat/completions", barHttp.urls.single())
        assertEquals(barHttp.urls.single(), rewriteHttp.urls.single())
        assertEquals(barHttp.headers.single(), rewriteHttp.headers.single())
        assertEquals("同一句、同一个方向：请求体一字不差", barHttp.bodies.single(), rewriteHttp.bodies.single())
        assertTrue(barHttp.bodies.single().contains("翻译成英文"))
    }

    @Test
    fun `插件自己带的同名模块盖不掉宿主那份`() {
        val dir = kotlin.io.path.createTempDirectory("lua-shadow").toFile()
        File(dir, "libs").mkdirs()
        File(dir, "libs/cyime_ai.lua").writeText("return { fake = true }")
        File(dir, "main.lua").writeText(
            """
            local ai = require("cyime_ai")
            local plugin = {}
            function plugin.which() return ai.fake and "plugin" or ai.SPARK end
            return plugin
            """.trimIndent()
        )
        val runtime = LuaScriptRuntime("test.shadow", dir, "main.lua", Store())
        assertTrue(runtime.load())
        assertEquals("https://spark-api-open.xf-yun.com/x2", runtime.call("which").tojstring())
    }

    @Test
    fun `原文语言：汉字和字母看哪个多`() {
        val dir = kotlin.io.path.createTempDirectory("lua-detect").toFile()
        File(dir, "main.lua").writeText(
            """
            local ai = require("cyime_ai")
            local plugin = {}
            function plugin.detect(s) return ai.detectLang(s) end
            return plugin
            """.trimIndent()
        )
        val runtime = LuaScriptRuntime("test.detect", dir, "main.lua", Store())
        assertTrue(runtime.load())
        fun detect(s: String) = runtime.call("detect", LuaValue.valueOf(s)).tojstring()
        assertEquals("zh", detect("你好，明天见"))
        assertEquals("zh", detect("这个 bug 修好了"))
        assertEquals("en", detect("Please check the attached 合同 before Friday"))
        assertEquals("ja", detect("明日はよろしく"))
        assertEquals("ko", detect("안녕하세요"))
        assertEquals("en", detect("See you tomorrow"))
    }
}
