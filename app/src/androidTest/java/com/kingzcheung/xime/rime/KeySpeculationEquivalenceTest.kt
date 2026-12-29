package com.kingzcheung.xime.rime

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.keyboard.FOURTEEN_KEY_NEIGHBORS
import com.kingzcheung.xime.keyboard.LetterKeyRect
import com.kingzcheung.xime.keyboard.encodeLetterNeighbors
import com.kingzcheung.xime.keyboard.letterNeighborsForEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * 26 键全拼、14 键、小鹤按下先算（真引擎），同 [T9SpeculationEquivalenceTest]：先算只能省时间，不能改结果。
 * 逐键比编码、拼音、上屏、翻页和候选；按下又取消、抬手是另一个键、接着退格，也要和没先算过一样。
 */
class KeySpeculationEquivalenceTest {
    private val engine get() = RimeEngine.getInstance()

    /** 屏幕上的三排字母，和键盘量出来交给引擎的是同一种邻键表。 */
    private fun rects(rows: List<String>) = rows.flatMapIndexed { y, row ->
        row.mapIndexed { x, c -> c to LetterKeyRect(x + y * .5f, y.toFloat(), 1f, 1f) } }.toMap()
    private val letters = encodeLetterNeighbors(rects(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")))
    private val merged = FOURTEEN_KEY_NEIGHBORS.encode(rects(listOf("QETUO", "ADGJl", "ZCBm")))

    private val full = listOf("jintianwanshangyiqichifanba", "womenmingtianzaishuo", "xianzaichufadehuadagaiyaoduojiu",
        "nihao", "shurufa", "zhege", "zhungguo", "xianshi")
    private val flypy = listOf("jbtmwjuhyiqiiifjba", "womfmktmzduo", "xmzdiufadehwdagdycdojq", "nihc", "uurufa", "vege")

    private fun describe(r: RimeProcessResult) = listOf(r.processed, r.inputText, r.preeditText, r.committedText, r.hasNextPage,
        r.hasPrevPage, r.candidates.joinToString("|") { it.text + "/" + it.comment }).joinToString("\n")

    private fun visible() = engine.readQueuedComposition().let { listOf(it?.input, it?.preedit) } to
        engine.getAllCandidates(30).map { it.text + "/" + it.comment }

    private fun check(schema: String, neighbors: String, texts: List<String>): Unit = runBlocking {
        assertTrue("没有邻键表", neighbors.isNotEmpty())
        assertTrue(RimeConfigHelper.prepareEngine(InstrumentationRegistry.getInstrumentation().targetContext))
        val previous = engine.getCurrentSchema()
        val ascii = engine.isAsciiMode()
        try {
            assertTrue("没有方案 $schema", engine.switchSchema(schema))
            engine.setOption("ascii_mode", false)
            val codes = texts.map { text -> text.map { c ->
                if (schema != "pinyin_14jian") c.code
                else engine.mergedLetterKeyCode(MergedLetterInput.groups.firstOrNull { c in it }?.first() ?: c) } }
            for (context in listOf(null, "今天晚上")) compare(schema, neighbors, codes, context)
        } finally {
            engine.clearQueuedComposition()
            engine.setNeighborMap("")
            engine.switchSchema(previous)
            engine.setOption("ascii_mode", ascii)
        }
    }

    private fun compare(schema: String, neighbors: String, codes: List<List<Int>>, context: String?) {
        fun clear() { engine.clearQueuedComposition(); engine.setNeighborMap(neighbors) }
        // 和按键路由一样：首键带上文，后面的键不带。
        fun press(i: Int, code: Int) = describe(
            if (i == 0) engine.processQueuedLetterKeyAndGetResult(code, 0, context) else engine.processQueuedKeyAndGetResult(code, 0))
        fun speculate(i: Int, code: Int) = engine.speculateKey(code, schema, neighbors, if (i == 0) context else null)
        fun other(all: List<Int>, code: Int) = all.first { it != code }

        var hits = 0
        var total = 0
        for (code in codes) {
            val name = "$schema context=$context code=${code.map(Int::toChar).joinToString("")}"
            clear()
            val plain = code.mapIndexed { i, k -> press(i, k) }
            assertTrue("$name 没出候选，比不出什么", "/" in plain.last())
            clear()
            code.forEachIndexed { i, k ->
                speculate(i, k)
                KeySpeculationMeter.clear()
                val got = press(i, k)
                total++
                if (KeySpeculationMeter.take() == "hit") hits++
                assertEquals("$name key#$i", plain[i], got)
            }

            // 按下又取消、抬手是另一个键：不留痕迹。
            clear()
            val seen = code.mapIndexed { i, k -> press(i, k) to visible() }
            clear()
            code.forEachIndexed { i, k ->
                if (i > 0) {
                    speculate(i, other(code, k))
                    assertEquals("$name cancel before key#$i", seen[i - 1].second, visible())
                }
                speculate(i, other(code, k))
                assertEquals("$name other key#$i", seen[i].first, press(i, k))
                assertEquals("$name other key#$i", seen[i].second, visible())
            }

            // 按着一个键没抬时退格进来：退的是已经打出的那个。
            fun backspaces(speculated: Boolean): List<Any> {
                clear()
                code.forEachIndexed { i, k -> if (speculated) speculate(i, k); press(i, k) }
                return List(code.size) { n ->
                    if (speculated) speculate(code.size - n, code[0])
                    describe(engine.deleteCompositionAndGetResult()) to visible()
                }
            }
            assertEquals("$name backspace", backspaces(false), backspaces(true))
        }
        Log.i("KeySpecEq", "$schema context=$context hits=$hits total=$total")
        assertTrue("$schema context=$context hits=$hits total=$total", hits * 100 >= total * 95)
    }

    @Test fun fullPinyin() = check("rime_ice", letters, full)
    @Test fun fourteenKeys() = check("pinyin_14jian", merged, full)
    @Test fun flypy() = check("double_pinyin_flypy",
        letterNeighborsForEngine(letters, neighborCorrection = true, doublePinyin = true, doublePinyinCorrection = false), flypy)
}
