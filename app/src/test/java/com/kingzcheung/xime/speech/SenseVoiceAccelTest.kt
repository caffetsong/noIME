package com.kingzcheung.xime.speech

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SenseVoiceAccelTest {

    @Test
    fun `supported Qualcomm Snapdragon SoCs are recognized accurately`() {
        assertTrue(SenseVoiceQnn.isSupportedSoc("SM8450"))
        assertTrue(SenseVoiceQnn.isSupportedSoc("SM8550"))
        assertTrue(SenseVoiceQnn.isSupportedSoc("SM8650"))
        assertTrue(SenseVoiceQnn.isSupportedSoc("SM8750"))
        assertTrue(SenseVoiceQnn.isSupportedSoc("SM7475"))
        assertFalse(SenseVoiceQnn.isSupportedSoc("SM6375"))
        assertFalse(SenseVoiceQnn.isSupportedSoc("MT6989"))
        assertFalse(SenseVoiceQnn.isSupportedSoc("Tensor G3"))
        assertFalse(SenseVoiceQnn.isSupportedSoc(""))
    }

    @Test
    fun `SenseVoice prompt language IDs match QNN graph table`() {
        assertEquals(0, SenseVoiceCtc.defaultLanguageId("auto"))
        assertEquals(3, SenseVoiceCtc.defaultLanguageId("zh"))
        assertEquals(4, SenseVoiceCtc.defaultLanguageId("en"))
        assertEquals(7, SenseVoiceCtc.defaultLanguageId("yue"))
        assertEquals(11, SenseVoiceCtc.defaultLanguageId("ja"))
        assertEquals(12, SenseVoiceCtc.defaultLanguageId("ko"))
    }

    @Test
    fun `splitFbankRanges cuts long utterances at quiet 6-frame aligned boundaries without gaps`() {
        val single = Array(960) { DoubleArray(80) { -4.0 } }
        assertEquals(listOf(0 until 960), SenseVoiceCtc.splitFbankRanges(single, 984))

        // 27 秒（2,700 帧），在第 900 帧与第 1,800 帧附近放置明显静音谷
        val longFb = Array(2700) { t ->
            val quiet = (t in 898..905) || (t in 1798..1805)
            DoubleArray(80) { if (quiet) -15.0 else -2.0 }
        }
        val slices = SenseVoiceCtc.splitFbankRanges(longFb, 984)
        assertEquals(3, slices.size)
        assertEquals(0, slices.first().first)
        assertEquals(2699, slices.last().last)
        for (i in 0 until slices.size - 1) {
            val len = slices[i].last - slices[i].first + 1
            assertTrue("slice $i length $len should align to LFR stride 6", len % 6 == 0)
            assertTrue("slice $i length $len must fit maxFrames", len <= 984)
            assertEquals(slices[i].last + 1, slices[i + 1].first)
        }
        // 第一刀应落在 898..906 的静音区间内
        assertTrue("first cut ${slices[0].last + 1} should hit quiet valley", (slices[0].last + 1) in 894..912)
    }

    @Test
    fun `SherpaProvider writes zero-spin session config and falls back cleanly on null context`() {
        assertEquals("cpu", SherpaProvider.cpuNoSpin(null))
        val tmp = Files.createTempDirectory("cyime-sherpa-nospin").toFile()
        try {
            val ctx = object : ContextWrapper(null) {
                override fun getNoBackupFilesDir() = tmp
                override fun getFilesDir() = tmp
            }
            val provider = SherpaProvider.cpuNoSpin(ctx)
            assertTrue("provider should be cpu:<path>, got $provider", provider.startsWith("cpu:"))
            val cfg = java.io.File(provider.removePrefix("cpu:"))
            assertTrue(cfg.isFile)
            val content = cfg.readText()
            assertTrue(content.contains("SessionConfig.session.intra_op.allow_spinning=0"))
            assertTrue(content.contains("SessionConfig.session.inter_op.allow_spinning=0"))
        } finally {
            tmp.deleteRecursively()
        }
    }
}
