package com.kingzcheung.xime.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 翻译、AI 改写、AI 回复的接口设置合成一份（[SharedAiConnection]）：旧的几份怎么搬、搬完插件文件里不再留，
 * 和最后用的不一样的旧的几份原样留着、能换回来。
 * 值在这里用明文代替密文；"" 算没填，"LOCKED" 模拟这会儿读不出（值还在，算填了）。
 */
class SharedAiConnectionTest {

    private class Mem(vararg pairs: Pair<String, String>) : SharedAiConnection.RawStore {
        val map = linkedMapOf(*pairs)
        override fun raw(key: String): String? = map[key]
        override fun put(key: String, raw: String) { map[key] = raw }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
        /** 现在用的（不含留着的）。 */
        val inUse get() = map.filterKeys { !it.startsWith(SharedAiConnection.KEPT) }
        fun kept(slot: String) = map.filterKeys { it.startsWith(SharedAiConnection.KEPT + slot + ".") }
            .mapKeys { it.key.removePrefix(SharedAiConnection.KEPT + slot + ".") }
    }

    private val rewrite = "com.kingzcheung.xime.plugin.ai_rewrite"
    private val translate = "com.kingzcheung.xime.plugin.translate"
    private val reply = "com.kingzcheung.xime.plugin.ai_reply"
    private val filled: (String) -> Boolean = { it.isNotBlank() }

    @Test
    fun `只在一个插件里填过：三个都用它`() {
        val files = mapOf(
            rewrite to Mem("baseUrl" to "https://api.openai.com/v1", "model" to "gpt-4o-mini", "prompts" to "[...]"),
            translate to Mem("apiKey" to "sk-t", "baseUrl" to "https://api.deepseek.com/v1", "model" to "deepseek-chat",
                "targetLang" to "日文", "itsKey" to "its"),
            reply to Mem(),
        )
        val shared = Mem()
        assertTrue(SharedAiConnection.migrate(files, shared, filled))
        assertEquals("sk-t", shared.map["apiKey"])
        assertEquals("https://api.deepseek.com/v1", shared.map["baseUrl"])
        assertEquals("deepseek-chat", shared.map["model"])
        // 插件里不再留接口设置；自己的设置（提示词、翻译成、讯飞机器翻译）不动
        assertEquals(mapOf("prompts" to "[...]"), files.getValue(rewrite).map)
        assertEquals(mapOf("targetLang" to "日文", "itsKey" to "its"), files.getValue(translate).map)
    }

    @Test
    fun `几份不一样：用 AI 改写的，一组一起搬`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "sk-r", "baseUrl" to "https://r/v1", "model" to "mr"),
            translate to Mem("apiKey" to "sk-t", "baseUrl" to "https://t/v1", "model" to "mt", "customHeaders" to "X: 1"),
            reply to Mem("sparkPassword" to "spark-reply"),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        assertEquals(mapOf("apiKey" to "sk-r", "baseUrl" to "https://r/v1", "model" to "mr", "sparkPassword" to "spark-reply"), shared.inUse)
        assertNull("不拿翻译的请求头配 AI 改写的地址", shared.map["customHeaders"])
        // 翻译自己填的那份原样留着，不再用；插件文件里不留
        assertEquals(mapOf("apiKey" to "sk-t", "baseUrl" to "https://t/v1", "model" to "mt", "customHeaders" to "X: 1"), shared.kept(translate))
        assertEquals(listOf(translate), SharedAiConnection.slots(shared))
        assertTrue(files.getValue(translate).map.isEmpty())
    }

    @Test
    fun `换上留着的那份：现在用的换进它的位置，再换一次回到原样`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "sk-r", "baseUrl" to "https://r/v1"),
            translate to Mem("apiKey" to "sk-t", "baseUrl" to "https://t/v1", "model" to "mt"),
            reply to Mem(),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        val before = shared.map.toMap()
        SharedAiConnection.use(shared, translate)
        assertEquals(mapOf("apiKey" to "sk-t", "baseUrl" to "https://t/v1", "model" to "mt"), shared.inUse)
        assertEquals(mapOf("apiKey" to "sk-r", "baseUrl" to "https://r/v1"), shared.kept(translate))
        SharedAiConnection.use(shared, translate)
        assertEquals(before, shared.map)
        SharedAiConnection.discard(shared, translate)
        assertTrue(SharedAiConnection.slots(shared).isEmpty())
        assertEquals(mapOf("apiKey" to "sk-r", "baseUrl" to "https://r/v1"), shared.map)
    }

    @Test
    fun `一样的不留，没填的不留，同一份不留两遍`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "sk-r"),
            translate to Mem("apiKey" to "sk-r"),
            reply to Mem("apiKey" to ""),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        assertTrue(SharedAiConnection.slots(shared).isEmpty())
        // 同一份旧备份恢复两次
        repeat(2) {
            SharedAiConnection.migrate(mapOf(rewrite to Mem(), translate to Mem("apiKey" to "sk-old"), reply to Mem()), shared, filled)
        }
        assertEquals("sk-old", shared.map["apiKey"])
        assertEquals(listOf(SharedAiConnection.EARLIER), SharedAiConnection.slots(shared))
        assertEquals(mapOf("apiKey" to "sk-r"), shared.kept(SharedAiConnection.EARLIER))
    }

    @Test
    fun `只打开过设置页、存着默认地址和模型的那份不留`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "sk-r", "baseUrl" to "https://r/v1", "model" to "mr"),
            // 只打开过设置页：没填密钥，地址和模型是自己填上的默认值
            translate to Mem("apiKey" to "", "baseUrl" to "https://api.openai.com/v1", "model" to "gpt-4o-mini"),
            reply to Mem("baseUrl" to "https://api.openai.com/v1", "model" to "gpt-4o-mini"),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        assertEquals(mapOf("apiKey" to "sk-r", "baseUrl" to "https://r/v1", "model" to "mr"), shared.inUse)
        assertTrue(SharedAiConnection.slots(shared).isEmpty())
        assertTrue(files.values.all { it.map.isEmpty() })
    }

    @Test
    fun `默认地址和模型和插件里自己填上的是同一个`() {
        val lua = java.io.File("../plugin-core/src/main/resources/com/kingzcheung/xime/plugin/core/builtin/cyime_ai.lua").readText()
        fun luaConst(name: String) = Regex("""M\.$name\s*=\s*"([^"]*)"""").find(lua)?.groupValues?.get(1)
        assertEquals(luaConst("DEFAULT_BASE_URL"), SharedAiConnection.DEFAULTS["baseUrl"])
        assertEquals(luaConst("DEFAULT_MODEL"), SharedAiConnection.DEFAULTS["model"])
    }

    @Test
    fun `没填密钥但地址或模型不是默认的（不用密钥的本地接口）照样留`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "sk-r"),
            translate to Mem("apiKey" to "", "baseUrl" to "http://192.168.1.5:11434/v1", "model" to "gpt-4o-mini"),
            reply to Mem("baseUrl" to "https://api.openai.com/v1", "model" to "qwen2.5"),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        assertEquals(listOf(translate, reply), SharedAiConnection.slots(shared))
        assertEquals("http://192.168.1.5:11434/v1", shared.kept(translate)["baseUrl"])
        assertEquals("qwen2.5", shared.kept(reply)["model"])
    }

    @Test
    fun `密文不同、解开一样的算同一份`() {
        val files = mapOf(rewrite to Mem("apiKey" to "enc1:sk"), translate to Mem("apiKey" to "enc2:sk"), reply to Mem())
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled) { a, b -> a.substringAfter(':') == b.substringAfter(':') }
        assertTrue(SharedAiConnection.slots(shared).isEmpty())
    }

    @Test
    fun `排前面的没填密钥：用填了的那个`() {
        val files = mapOf(
            rewrite to Mem("apiKey" to "", "baseUrl" to "https://api.openai.com/v1"),
            translate to Mem(),
            reply to Mem("apiKey" to "sk-reply", "baseUrl" to "https://reply/v1"),
        )
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, filled)
        assertEquals("sk-reply", shared.map["apiKey"])
        assertEquals("https://reply/v1", shared.map["baseUrl"])
    }

    @Test
    fun `恢复旧备份：带了密钥的盖过现在的，只带地址的不拿空密钥盖`() {
        val shared = Mem("apiKey" to "sk-now", "baseUrl" to "https://now/v1")
        val onlyUrl = mapOf(rewrite to Mem(), translate to Mem("baseUrl" to "https://old/v1"), reply to Mem())
        assertTrue(SharedAiConnection.migrate(onlyUrl, shared, filled))
        assertEquals("sk-now", shared.map["apiKey"])
        assertEquals("https://now/v1", shared.map["baseUrl"])
        assertTrue(onlyUrl.getValue(translate).map.isEmpty())

        // 只带地址的那份也留着
        assertEquals(mapOf("baseUrl" to "https://old/v1"), shared.kept(translate))

        val withKey = mapOf(rewrite to Mem(), translate to Mem("apiKey" to "sk-old", "baseUrl" to "https://old/v1"), reply to Mem())
        SharedAiConnection.migrate(withKey, shared, filled)
        assertEquals("sk-old", shared.map["apiKey"])
        assertEquals("https://old/v1", shared.map["baseUrl"])
        // 被换下来的、之前用的那份留着，能换回来
        assertEquals(mapOf("apiKey" to "sk-now", "baseUrl" to "https://now/v1"), shared.kept(SharedAiConnection.EARLIER))
    }

    @Test
    fun `读不出但还在的密钥算填了，原样搬`() {
        val files = mapOf(rewrite to Mem("apiKey" to "LOCKED"), translate to Mem("apiKey" to "sk-t"), reply to Mem())
        val shared = Mem()
        SharedAiConnection.migrate(files, shared, { it == "LOCKED" || it.isNotBlank() })
        assertEquals("LOCKED", shared.map["apiKey"])
        assertEquals(mapOf("apiKey" to "sk-t"), shared.kept(translate))
    }

    @Test
    fun `搬过一次再来不动`() {
        val files = mapOf(rewrite to Mem("apiKey" to "sk-r"), translate to Mem(), reply to Mem())
        val shared = Mem()
        assertTrue(SharedAiConnection.migrate(files, shared, filled))
        assertFalse(SharedAiConnection.migrate(files, shared, filled))
        assertEquals(mapOf("apiKey" to "sk-r"), shared.map)
    }

    @Test
    fun `只有这三个插件、只有接口的几个键共用`() {
        assertTrue(SharedAiConnection.isShared(translate, "apiKey"))
        assertTrue(SharedAiConnection.isShared(reply, "sparkPassword"))
        assertFalse(SharedAiConnection.isShared(translate, "provider"))
        assertFalse(SharedAiConnection.isShared(translate, "itsKey"))
        assertFalse(SharedAiConnection.isShared(rewrite, "targetLang"))
        assertFalse(SharedAiConnection.isShared("com.kingzcheung.xime.plugin.caption", "apiKey"))
    }
}
