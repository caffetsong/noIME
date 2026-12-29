package com.kingzcheung.xime.rime

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * 九键按下先算（真引擎）：先算只能省时间，不能改结果。
 * 同一串数字，先算着打和不先算着打，每一键的编码、拼音、候选、左栏都必须一样；中途撤掉（长按、滑走、别的操作进来）、
 * 抬手是另一个键、接着退格，也都要和没先算过一样。
 */
class T9SpeculationEquivalenceTest {
    private val schema = "t9_pinyin"
    private val engine get() = RimeEngine.getInstance()

    /** 日常长句、短词、单键连打、打错的串。 */
    private val codes = listOf(
        "jintianwanshangyiqichifanba", "womenmingtianzaishuobaxianzaihenmang", "nihao", "shurufa",
        "xianzaichufadehuadagaiyaoduojiu", "zhege").map { it.map(::digit).joinToString("") } +
        listOf("2222222", "9999", "7426498", "64426838426")

    private fun digit(c: Char) = when (c) {
        in 'a'..'c' -> '2'; in 'd'..'f' -> '3'; in 'g'..'i' -> '4'; in 'j'..'l' -> '5'
        in 'm'..'o' -> '6'; in 'p'..'s' -> '7'; in 't'..'v' -> '8'; else -> '9'
    }

    private fun describe(r: RimeProcessResult?) = r?.let {
        listOf(it.inputText, it.preeditText, it.committedText, it.hasNextPage, it.hasPrevPage, it.t9PanelState,
            it.candidates.joinToString("|") { c -> c.text + "/" + c.comment }).joinToString("\n")
    }

    private fun press(d: Char) = describe(engine.processQueuedT9KeyAndGetResult(d.code, "")?.state)
    /** 抬手前界面可能读到的东西。 */
    private fun visible() = engine.readQueuedComposition().let { listOf(it?.input, it?.preedit) } to
        engine.getAllCandidates(30).map { it.text + "/" + it.comment }
    private fun clear() { engine.clearQueuedT9Composition(); engine.clearQueuedComposition() }

    private fun inT9(block: () -> Unit): Unit = runBlocking {
        assertTrue(RimeConfigHelper.prepareEngine(InstrumentationRegistry.getInstrumentation().targetContext))
        val previous = engine.getCurrentSchema()
        val ascii = engine.isAsciiMode()
        try {
            assertTrue(engine.switchSchema(schema))
            engine.setOption("ascii_mode", false)
            clear()
            block()
        } finally {
            clear()
            engine.switchSchema(previous)
            engine.setOption("ascii_mode", ascii)
        }
    }

    @Test fun speculatedDigitsGiveExactlyTheSameResult() = inT9 {
        var hits = 0
        var total = 0
        for (code in codes) {
            clear()
            val plain = code.map(::press)
            assertTrue("code=$code 没出候选，比不出什么", plain.all { it != null && "/" in it })
            clear()
            code.forEachIndexed { i, d ->
                engine.speculateT9Digit(d.code, schema, "")
                KeySpeculationMeter.clear()
                val got = press(d)
                total++
                if (KeySpeculationMeter.take() == "hit") hits++
                assertEquals("code=$code key#$i", plain[i], got)
            }
        }
        Log.i("T9SpecEq", "hits=$hits total=$total")
        // 一条路从没生效过才有的这个测试：绝大多数键必须真的取用了先算。
        assertTrue("hits=$hits total=$total", hits >= total * 9 / 10)
    }

    @Test fun aCancelledDigitLeavesNoTrace() = inT9 {
        for (code in codes) {
            clear()
            val plain = code.map { press(it) to visible() }
            clear()
            code.forEachIndexed { i, d ->
                if (i > 0) {
                    // 按下另一个键又没成点按：界面随便读一下就该看到按下前的样子。
                    engine.speculateT9Digit(if (d == '9') '2'.code else d.code + 1, schema, "")
                    assertEquals("code=$code cancel before key#$i", plain[i - 1].second, visible())
                }
                // 先算的是一个键、抬手的是另一个键。
                engine.speculateT9Digit(if (d == '2') '9'.code else d.code - 1, schema, "")
                assertEquals("code=$code key#$i", plain[i].first, press(d))
                assertEquals("code=$code key#$i", plain[i].second, visible())
            }
        }
    }

    @Test fun backspaceAfterSpeculationMatches() = inT9 {
        fun run(speculate: Boolean) = codes.map { code ->
            clear()
            for (d in code) { if (speculate) engine.speculateT9Digit(d.code, schema, ""); press(d) }
            List(code.length) {
                // 按着一个数字没抬时退格进来：退的是已经打出的那个，不是先算的。
                if (speculate) engine.speculateT9Digit('4'.code, schema, "")
                describe(engine.processQueuedT9KeyAndGetResult(0xff08, "")?.state) to visible()
            }
        }
        val plain = run(false)
        val speculated = run(true)
        codes.indices.forEach { c -> plain[c].indices.forEach { i ->
            assertEquals("code=${codes[c]} backspace#$i", plain[c][i], speculated[c][i]) } }
    }
}
