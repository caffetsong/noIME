package com.kingzcheung.xime.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CtcHotwordSearchTest {
    // token：0 空白，1 燕，2 飞，3 烟，4 绯，5 花
    private fun frame(vararg p: Pair<Int, Float>) = CtcHotwordSearch.Frame(
        p.map { it.first }.toIntArray(), p.map { it.second }.toFloatArray(), p.firstOrNull { it.first == 0 }?.second ?: -20f)

    private val yanfei = listOf(
        frame(1 to -0.5f, 3 to -1.2f, 0 to -3f), frame(0 to -0.1f, 1 to -3f),
        frame(2 to -0.4f, 4 to -1.3f, 0 to -3f), frame(0 to -0.1f, 2 to -3f))

    @Test fun withoutWords_sameAsGreedy() {
        assertArrayEquals(intArrayOf(1, 2), CtcHotwordSearch(emptyList()).search(yanfei))
    }

    @Test fun userWordWinsWhenAcousticallyClose() {
        assertArrayEquals(intArrayOf(3, 4), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 3f)).search(yanfei))
    }

    @Test fun gatedSearch_wordWinsOnlyWhereTheSoundIsUnclear() {
        val plain = CtcHotwordSearch(emptyList())
        // 「燕飞」比「烟绯」在声音上可能性高 e^1.6：门槛 2 时词表还能改，门槛 1（应用里用的）时留听到的。
        assertArrayEquals(intArrayOf(3, 4), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 3f)).searchGated(yanfei, plain, 2f))
        assertArrayEquals(intArrayOf(1, 2), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 3f))
            .searchGated(yanfei, plain, VoiceWords.SV_ACOUSTIC_GATE))
        // 词表里的词本来就是听到的那个：照旧。
        assertArrayEquals(intArrayOf(1, 2), CtcHotwordSearch(listOf(intArrayOf(1, 2) to 1f)).searchGated(yanfei, plain, VoiceWords.SV_ACOUSTIC_GATE))
        // 两种写法声音上几乎一样（差 0.2）：词表的词赢。
        val close = listOf(frame(1 to -0.6f, 3 to -0.7f, 0 to -4f), frame(0 to -0.1f), frame(2 to -0.6f, 4 to -0.7f, 0 to -4f), frame(0 to -0.1f))
        assertArrayEquals(intArrayOf(3, 4), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 1f)).searchGated(close, plain, VoiceWords.SV_ACOUSTIC_GATE))
    }

    @Test fun brokenPartialMatch_givesBonusBack() {
        // 「烟」比「燕」差 0.2，下一字明显是「花」：半路的 +2 要退回，留「燕花」。
        val frames = listOf(frame(1 to -0.6f, 3 to -0.8f, 0 to -4f), frame(5 to -0.1f, 4 to -6f, 0 to -4f), frame(0 to -0.05f, 5 to -4f))
        assertArrayEquals(intArrayOf(1, 5), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 2f)).search(frames))
    }

    @Test fun repeatsNeedABlankBetween_certainBlankFramesSkip() {
        val frames = listOf(frame(3 to -0.01f, 0 to -5f), frame(3 to -0.01f, 0 to -5f), frame(0 to -0.0001f, 3 to -9f), frame(3 to -0.01f, 0 to -5f))
        assertArrayEquals(intArrayOf(3, 3), CtcHotwordSearch(listOf(intArrayOf(3, 4) to 3f)).search(frames))
    }

    @Test fun fbankMatchesKaldiReference() {
        // 0.1 s：440 Hz 正弦 0.1 + 3 kHz 余弦 0.01；参考值来自 numpy 版 kaldi fbank（与 sherpa-onnx 特征一致）。
        val x = FloatArray(1600) { (0.1 * sin(2 * PI * 440 * it / 16000.0) + 0.01 * cos(2 * PI * 3000 * it / 16000.0)).toFloat() }
        val f = SenseVoiceCtc.fbank(x)
        assertEquals(8, f.size)
        assertEquals(8.1648, f[0][0], 1e-3); assertEquals(8.7181, f[0][10], 1e-3); assertEquals(9.6424, f[0][40], 1e-3)
        assertEquals(8.9349, f[3][79], 1e-3); assertEquals(11.4732, f[7][20], 1e-3)
    }
}
