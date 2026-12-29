package com.kingzcheung.xime.speech

import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 真实服务端联调（本机有 doubao_creds.json 与测试 wav 时运行）：
 * 用参照实现同样的协议跑一遍 [DoubaoImeApi.LiveSession]（JVM，直接走网络）。
 */
class DoubaoImeLiveTest {
    @Test
    fun liveSessionTranscribesWav() {
        val credsFile = File(System.getenv("DOUBAO_CREDS_FILE") ?: "E:/kaifa/wetype/out/doubao/doubao_creds.json")
        val wavFile = File(System.getenv("DOUBAO_TEST_WAV") ?: "E:/kaifa/wetype/out/tts_test.wav")
        assumeTrue("缺少凭证或测试音频，跳过", credsFile.exists() && wavFile.exists())
        val json = credsFile.readText()
        fun field(name: String) = Regex("\"$name\"\\s*:\\s*\"?([^\",}]+)").find(json)?.groupValues?.get(1)?.trim() ?: ""
        val creds = DoubaoImeCreds.Creds(field("device_id"), field("install_id"), field("cdid"), field("token"))
        val pcm = wavPcm(wavFile.readBytes())
        val partials = ArrayList<String>()
        val session = DoubaoImeApi.LiveSession(
            OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
            { creds },
        ) { partials.add(it) }
        var from = 0
        while (from < pcm.size) {
            val n = minOf(3200, pcm.size - from)
            session.feed(pcm.copyOfRange(from, from + n))
            from += n
        }
        val text = session.finish(40_000)
        println("DOUBAO LIVE final=$text partials=${partials.size}")
        assertTrue("no text: '$text'", text.contains("今天") || text.contains("语音"))
    }

    /** 两段带停顿的语音：验证多段结果合并（speech_pcm + 结果合并器端到端）。 */
    @Test
    fun liveSessionMergesTwoSegments() {
        val credsFile = File(System.getenv("DOUBAO_CREDS_FILE") ?: "E:/kaifa/wetype/out/doubao/doubao_creds.json")
        val wav1 = File(System.getenv("DOUBAO_TEST_WAV") ?: "E:/kaifa/wetype/out/tts_test.wav")
        val wav2 = File(System.getenv("DOUBAO_TEST_WAV2") ?: "E:/kaifa/wetype/out/tts_test2.wav")
        assumeTrue("缺少凭证或测试音频，跳过", credsFile.exists() && wav1.exists() && wav2.exists())
        val json = credsFile.readText()
        fun field(name: String) = Regex("\"$name\"\\s*:\\s*\"?([^\",}]+)").find(json)?.groupValues?.get(1)?.trim() ?: ""
        val creds = DoubaoImeCreds.Creds(field("device_id"), field("install_id"), field("cdid"), field("token"))
        val pcm1 = wavPcm(wav1.readBytes())
        val pcm2 = wavPcm(wav2.readBytes())
        // 两段之间留 0.6 秒静音，让服务端切成两个 VAD 段。
        val silence = ByteArray(32000)
        val pcm = pcm1 + silence + pcm2
        val partials = ArrayList<String>()
        val session = DoubaoImeApi.LiveSession(
            OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
            { creds },
        ) { partials.add(it) }
        var from = 0
        while (from < pcm.size) {
            val n = minOf(3200, pcm.size - from)
            session.feed(pcm.copyOfRange(from, from + n))
            from += n
            Thread.sleep(5)
        }
        val text = session.finish(40_000)
        println("DOUBAO LIVE 2seg final=$text partials=${partials.size}")
        assertTrue("missing first segment: '$text'", text.contains("今天") || text.contains("天气"))
        assertTrue("missing second segment: '$text'", text.contains("你好") || text.contains("世界"))
    }

    private fun wavPcm(wav: ByteArray): ByteArray {
        var i = 12
        while (i + 8 <= wav.size) {
            val id = String(wav, i, 4, Charsets.US_ASCII)
            val size = (wav[i + 4].toInt() and 0xFF) or ((wav[i + 5].toInt() and 0xFF) shl 8) or
                ((wav[i + 6].toInt() and 0xFF) shl 16) or ((wav[i + 7].toInt() and 0xFF) shl 24)
            if (id == "data") return wav.copyOfRange(i + 8, minOf(wav.size, i + 8 + size))
            i += 8 + size + (size and 1)
        }
        throw IllegalArgumentException("no data chunk")
    }
}
