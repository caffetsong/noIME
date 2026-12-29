package com.kingzcheung.xime.rime

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * 14 键按偏到上下、左右相邻的合并键，改正的词句要留在候选里（12-14 平板 gi7：o 按成 ui 键打 zhungguo，展开候选里也没有中国）。
 * 打对的读法照旧第一个。
 */
class FourteenKeySlipRecoveryTest {
    @Test fun slipOntoTheNeighbouringKeyKeepsTheCorrectedWord(): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(InstrumentationRegistry.getInstrumentation().targetContext))
        val engine = RimeEngine.getInstance()
        val previous = engine.getCurrentSchema()
        val ascii = engine.isAsciiMode()
        try {
            assertTrue(engine.switchSchema("pinyin_14jian"))
            engine.setOption("ascii_mode", false)
            // 打对：中国第一个。
            assertTrue(engine.setInput("ZGOBGGUO"))
            assertEquals("中国", engine.getAllCandidates(10).first().text)
            engine.clearQueuedComposition()
            // o 按成 ui 键：打的读法照旧第一个，中国留在前面几个里（以前一个改正名额被「在英国」占了，中国整个没了）。
            assertTrue(engine.setInput("ZGUBGGUO"))
            val slipped = engine.getAllCandidates(30).map { it.text }
            assertNotEquals("中国", slipped.first())
            assertTrue("candidates=$slipped", "中国" in slipped.take(8))
            engine.clearQueuedComposition()
        } finally {
            engine.clearQueuedComposition()
            engine.switchSchema(previous)
            engine.setOption("ascii_mode", ascii)
        }
    }
}
