package com.kingzcheung.xime.translate

import com.kingzcheung.xime.plugin.core.config.PluginConfigStore
import com.kingzcheung.xime.plugin.core.lua.OfflineTranslateHostApi
import com.kingzcheung.xime.plugin.core.lua.OfflineTranslateStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ClipboardTranslatorTest {
    private class MapConfigStore(
        initial: Map<String, String> = emptyMap(),
        private val unreadableKeys: Set<String> = emptySet(),
    ) : PluginConfigStore {
        private val data = LinkedHashMap(initial)
        override fun get(key: String): String? = data[key]
        override fun set(key: String, value: String) { data[key] = value }
        override fun remove(key: String) { data.remove(key) }
        override fun keys(): Set<String> = data.keys
        override fun isUnreadable(key: String): Boolean = key in unreadableKeys
    }

    private class FakeOffline(
        var state: OfflineTranslateStatus = OfflineTranslateStatus(OfflineTranslateHostApi.STATE_READY, 100, 45),
        var result: Result<String> = Result.success("offline output"),
    ) : OfflineTranslateBackend {
        var calls = 0
        var lastPair: Pair<String, String>? = null
        override fun status(from: String, to: String): OfflineTranslateStatus = state
        override suspend fun translate(text: String, from: String, to: String): Result<String> {
            calls++
            lastPair = from to to
            return result
        }
        override fun download(from: String, to: String): String? = null
    }

    /** 以前直接交给 OkHttp，抛出来的异常没人接：一打开翻译键盘就退出，异常文字里还带着整个密钥。 */
    @Test fun aKeyOrHeaderWithChineseIsExplainedInsteadOfCrashing() {
        fun check(vararg headers: Pair<String, String>) = ClipboardTranslator.unsendableHeader(mapOf(*headers))
        assertNull(check("Content-Type" to "application/json", "Authorization" to "Bearer sk-abc_123.XYZ"))
        val key = check("Authorization" to "Bearer sk-secret密钥")
        assertEquals("密钥里有多余的文字，请重新粘贴密钥", key)
        assertFalse(key!!.contains("sk-secret"))
        assertTrue(check("Authorization" to "Bearer sk-abc", "X-Title" to "翻译")!!.contains("X-Title"))
        assertNotNull(check("X-Title" to "a\nb"))
        assertNull(check("X-Title" to "CyIME\tkeyboard ~"))
        // 查过能发的，OkHttp 真的收
        okhttp3.Request.Builder().url("https://example.com/").header("X-Title", "CyIME\tkeyboard ~").build()
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            okhttp3.Request.Builder().url("https://example.com/").header("X-Title", "翻译")
        }
    }

    @Test fun onlineIsPreferredOverOfflineWhenApiConfigured() = runTest {
        val provider = OnlineTranslateProvider.OpenAi("https://api.example.com/v1", "gpt-4o-mini", "sk-test123456")
        val offline = FakeOffline()
        var onlineCalls = 0
        val res = ClipboardTranslator.executeTranslate(
            text = "Hello world",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.ZH,
            choice = TranslateEngineChoice.AUTO,
            provider = provider,
            onlineBackend = { _, _, from, to ->
                onlineCalls++
                assertNull(from)
                assertEquals(TranslateLanguage.ZH, to)
                OnlineCallOutcome.Success("你好世界")
            },
            offlineBackend = offline,
        )
        assertEquals(1, onlineCalls)
        assertEquals(0, offline.calls)
        val ok = res as ClipboardTranslateResult.Success
        assertEquals("你好世界", ok.text)
        assertEquals(TranslateEngineUsed.ONLINE, ok.engine)
        assertNull(ok.fallbackNote)
    }

    @Test fun networkErrorAutoFallsBackToReadyOfflineModel() = runTest {
        val provider = OnlineTranslateProvider.OpenAi("https://api.example.com/v1", "gpt-4o-mini", "sk-test123456")
        val offline = FakeOffline(result = Result.success("你好世界"))
        val res = ClipboardTranslator.executeTranslate(
            text = "Hello world",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.ZH,
            choice = TranslateEngineChoice.AUTO,
            provider = provider,
            onlineBackend = { _, _, _, _ -> OnlineCallOutcome.NetworkError("连不上接口：timeout") },
            offlineBackend = offline,
        )
        assertEquals(1, offline.calls)
        assertEquals("en" to "zh", offline.lastPair)
        val ok = res as ClipboardTranslateResult.Success
        assertEquals("你好世界", ok.text)
        assertEquals(TranslateEngineUsed.OFFLINE, ok.engine)
        assertNotNull(ok.fallbackNote)
    }

    @Test fun apiErrorSurfacesErrorAndOffersOfflineSwitch() = runTest {
        val provider = OnlineTranslateProvider.OpenAi("https://api.example.com/v1", "gpt-4o-mini", "sk-test123456")
        val offline = FakeOffline()
        val res = ClipboardTranslator.executeTranslate(
            text = "Hello world",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.ZH,
            choice = TranslateEngineChoice.AUTO,
            provider = provider,
            onlineBackend = { _, _, _, _ -> OnlineCallOutcome.ApiError("密钥不对或没有权限（401）") },
            offlineBackend = offline,
        )
        assertEquals(0, offline.calls)
        val err = res as ClipboardTranslateResult.Error
        assertTrue(err.message.contains("401"))
        assertTrue(err.canSwitchOffline)
        assertTrue(err.canOpenSettings)
    }

    @Test fun noApiKeyUsesBuiltInOfflineAndPromptsDownloadWhenMissing() = runTest {
        val readyOffline = FakeOffline(result = Result.success("Good morning"))
        val ok = ClipboardTranslator.executeTranslate(
            text = "早上好",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.EN,
            choice = TranslateEngineChoice.AUTO,
            provider = OnlineTranslateProvider.None,
            onlineBackend = { _, _, _, _ -> error("online must not be called") },
            offlineBackend = readyOffline,
        ) as ClipboardTranslateResult.Success
        assertEquals("Good morning", ok.text)
        assertEquals(TranslateEngineUsed.OFFLINE, ok.engine)
        assertEquals("zh" to "en", readyOffline.lastPair)

        val missingOffline = FakeOffline(
            state = OfflineTranslateStatus(OfflineTranslateHostApi.STATE_MISSING, 0, 52),
        )
        val need = ClipboardTranslator.executeTranslate(
            text = "早上好",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.EN,
            choice = TranslateEngineChoice.AUTO,
            provider = OnlineTranslateProvider.None,
            onlineBackend = { _, _, _, _ -> error("online must not be called") },
            offlineBackend = missingOffline,
        ) as ClipboardTranslateResult.NeedOfflineModel
        assertEquals(TranslateLanguage.ZH, need.from)
        assertEquals(TranslateLanguage.EN, need.to)
        assertEquals(52, need.sizeMb)
    }

    @Test fun explicitOfflineChoiceSkipsOnlineApiEvenWhenConfigured() = runTest {
        val provider = OnlineTranslateProvider.OpenAi("https://api.example.com/v1", "gpt-4o-mini", "sk-test123456")
        val offline = FakeOffline(result = Result.success("离线译文"))
        var onlineCalls = 0
        val ok = ClipboardTranslator.executeTranslate(
            text = "Hello",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.ZH,
            choice = TranslateEngineChoice.OFFLINE,
            provider = provider,
            onlineBackend = { _, _, _, _ -> onlineCalls++; OnlineCallOutcome.Success("在线译文") },
            offlineBackend = offline,
        ) as ClipboardTranslateResult.Success
        assertEquals(0, onlineCalls)
        assertEquals(1, offline.calls)
        assertEquals("离线译文", ok.text)
        assertEquals(TranslateEngineUsed.OFFLINE, ok.engine)
    }

    @Test fun resolvesSharedProvidersAndDirectionsCleanly() {
        val openAi = ClipboardTranslator.resolveOnlineProvider(
            MapConfigStore(mapOf("apiKey" to "sk-abc", "baseUrl" to "https://api.deepseek.com/v1/", "model" to "deepseek-chat")),
        ) as OnlineTranslateProvider.OpenAi
        assertEquals("https://api.deepseek.com/v1", openAi.baseUrl)
        assertEquals("deepseek-chat", openAi.model)
        assertTrue(ClipboardTranslator.isOnlineConfigured(openAi))

        // 没填 apiKey 但共享配置里有星火密钥时直接复用星火
        val spark = ClipboardTranslator.resolveOnlineProvider(
            MapConfigStore(mapOf("sparkPassword" to "pwd-123")),
        ) as OnlineTranslateProvider.Spark
        assertEquals("pwd-123", spark.apiPassword)

        val itsIncomplete = ClipboardTranslator.resolveOnlineProvider(
            MapConfigStore(mapOf("provider" to ClipboardTranslator.ITS_URL, "itsAppId" to "id")),
        )
        assertTrue(itsIncomplete is OnlineTranslateProvider.Incomplete)

        assertFalse(ClipboardTranslator.isOnlineConfigured(ClipboardTranslator.resolveOnlineProvider(MapConfigStore())))

        // 英文复制进来默认翻中文，中文复制进来默认翻英文（或上次选的非中文语言）
        assertEquals(
            TranslateDirectionState(TranslateLanguage.AUTO, TranslateLanguage.ZH),
            ClipboardTranslator.resolveInitialDirection("Hello there", TranslateLanguage.AUTO, TranslateLanguage.EN, TranslateLanguage.ZH),
        )
        assertEquals(
            TranslateDirectionState(TranslateLanguage.AUTO, TranslateLanguage.JA),
            ClipboardTranslator.resolveInitialDirection("今天天气不错", TranslateLanguage.AUTO, TranslateLanguage.JA, TranslateLanguage.ZH),
        )
        // 中英混合文本用户手动把目标切成中文时，离线也能识别其中的英文并走 en->zh
        assertEquals(
            TranslateLanguage.EN to TranslateLanguage.ZH,
            ClipboardTranslator.resolveOfflinePair("CyIME Conversation Log 我判断你的真实目的是测试", TranslateLanguage.AUTO, TranslateLanguage.ZH),
        )
    }

    @Test fun cleansModelOutputMasksSecretsAndParsesXunfeiIts() {
        assertEquals("Hello world", ClipboardTranslator.cleanModelOutput("<think>hmm</think>\n```\n译文：“Hello world”\n```"))
        val masked = ClipboardTranslator.extractServerMessage(
            """{"error":{"message":"Invalid key sk-secret99999 and my-secret-token"}}""",
            "my-secret-token",
        )
        assertFalse(masked.contains("sk-secret99999"))
        assertFalse(masked.contains("my-secret-token"))

        val inner = Base64.getEncoder().encodeToString("""{"trans_result":{"dst":"你好"}}""".toByteArray())
        val its = ClipboardTranslator.parseXunfeiItsResponse("""{"header":{"code":0},"payload":{"result":{"text":"$inner"}}}""")
        assertEquals(OnlineCallOutcome.Success("你好"), its)
    }
}
