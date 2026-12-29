package com.kingzcheung.xime.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechHubTest {
    private class FakeEngine(
        override var availability: EngineAvailability = EngineAvailability.READY,
        override var maxChunkLength: Int = 500,
    ) : TtsEngine {
        lateinit var events: TtsEngineEvents
        val spoken = mutableListOf<List<SpeechChunk>>()
        var halts = 0

        override fun attach(events: TtsEngineEvents) {
            this.events = events
        }

        override fun say(chunks: List<SpeechChunk>, flush: Boolean) {
            spoken += chunks
        }

        override fun halt() {
            halts++
        }
    }

    @Test fun refusesEmptySensitiveTooLongAndUnavailable() {
        val engine = FakeEngine()
        val hub = SpeechHub(engine, SpeechLimits(userChars = 10, automationChars = 5))

        assertEquals(SpeechResult.Refused(SpeechRefusal.EMPTY), hub.speak(SpeechRequest("  ...  ", SpeechSource.CLIPBOARD)))
        assertEquals(
            SpeechResult.Refused(SpeechRefusal.SENSITIVE),
            hub.speak(SpeechRequest("pass1234", SpeechSource.CLIPBOARD, sensitive = true)),
        )
        assertEquals(
            SpeechResult.Refused(SpeechRefusal.TOO_LONG),
            hub.speak(SpeechRequest("12345678901", SpeechSource.CLIPBOARD)),
        )
        engine.availability = EngineAvailability.UNAVAILABLE
        assertEquals(
            SpeechResult.Refused(SpeechRefusal.NO_ENGINE),
            hub.speak(SpeechRequest("你好", SpeechSource.CLIPBOARD)),
        )
        assertTrue(engine.spoken.isEmpty())
    }

    @Test fun userInterruptsUserButAutomationQueuesBehindUser() {
        val engine = FakeEngine()
        val hub = SpeechHub(engine)

        val r1 = hub.speak(SpeechRequest("你好世界", SpeechSource.CLIPBOARD, tag = "text:1")) as SpeechResult.Started
        assertEquals(SpeechNow(SpeechSource.CLIPBOARD, "text:1"), hub.speaking)
        assertEquals("zh", engine.spoken.last().first().language)

        // 自动调用方不能打断用户朗读，只能排队
        val auto = hub.speak(SpeechRequest("hello", SpeechSource.AUTOMATION, tag = "auto")) as SpeechResult.Started
        assertEquals(SpeechNow(SpeechSource.CLIPBOARD, "text:1"), hub.speaking)
        assertEquals(0, engine.halts)

        // 用户手动点翻译朗读会顶掉当前和排队项
        val r2 = hub.speak(SpeechRequest("Hello world", SpeechSource.TRANSLATE, language = "en", tag = "result")) as SpeechResult.Started
        assertFalse(r1.handle.active)
        assertFalse(auto.handle.active)
        assertTrue(r2.handle.active)
        assertEquals(SpeechNow(SpeechSource.TRANSLATE, "result"), hub.speaking)
        assertEquals("en", engine.spoken.last().first().language)

        // 停止 TRANSLATE 来源后恢复空闲
        hub.stop(SpeechSource.TRANSLATE)
        assertNull(hub.speaking)
        assertFalse(r2.handle.active)
    }

    @Test fun speechTextDetectsLanguagesAndSplitsSentences() {
        assertEquals("zh", SpeechText.guessLanguage("今天天气不错"))
        assertEquals("ja", SpeechText.guessLanguage("今日はいい天気ですね"))
        assertEquals("ko", SpeechText.guessLanguage("안녕하세요 반갑습니다"))
        assertEquals("en", SpeechText.guessLanguage("Hello world 3.14"))
        assertNull(SpeechText.guessLanguage("12345"))

        val pieces = SpeechText.chunks("第一句很短。第二句也很短！第三句结束。", 12)
        assertTrue(pieces.size >= 2)
        assertTrue(pieces.all { it.length <= 12 })
    }
}
